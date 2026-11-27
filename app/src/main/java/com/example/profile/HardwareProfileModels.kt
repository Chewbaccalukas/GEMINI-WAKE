package com.example.profile

import android.os.Build
import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.roundToInt

enum class HardwareTargetKey(val displayName: String, val subtitle: String) {
    LENOVO_TB336FU(
        displayName = "Lenovo IdeaTab Gen 2",
        subtitle = "TB336FU • 800×1280dp Wide Two-Pane & Desk Far-Field"
    ),
    SAMSUNG_SM_N981U(
        displayName = "Samsung Galaxy Note 20 5G",
        subtitle = "SM-N981U • 412×915dp Compact Handheld & S-Pen"
    ),
    GENERAL_ANDROID(
        displayName = "General Android",
        subtitle = "Universal Adaptive Baseline Profile"
    );

    companion object {
        fun fromNameOrNull(raw: String?): HardwareTargetKey? {
            val clean = raw?.trim()?.uppercase(Locale.US) ?: return null
            return entries.firstOrNull { it.name == clean }
        }

        fun detectFromBuild(
            manufacturer: String = Build.MANUFACTURER.orEmpty(),
            model: String = Build.MODEL.orEmpty(),
            smallestScreenWidthDp: Int = 412
        ): HardwareTargetKey {
            val combined = "$manufacturer $model".uppercase(Locale.US)
            return when {
                combined.contains("TB336FU") ||
                    combined.contains("IDEATAB") ||
                    (combined.contains("LENOVO") && smallestScreenWidthDp >= 600) -> LENOVO_TB336FU
                combined.contains("SM-N981") ||
                    combined.contains("NOTE20") ||
                    combined.contains("NOTE 20") -> SAMSUNG_SM_N981U
                else -> GENERAL_ANDROID
            }
        }
    }
}

enum class SyncCheckupStatus(val badgeLabel: String) {
    SYNC_VERIFIED("SYNC_VERIFIED"),
    SYNC_DEGRADED("SYNC_DEGRADED"),
    AUTH_SESSION_STALE("AUTH_SESSION_STALE"),
    UNAUTHENTICATED("LOCAL_ONLY_NO_AUTH");

    companion object {
        fun fromName(raw: String?): SyncCheckupStatus {
            val clean = raw?.trim()?.uppercase(Locale.US) ?: return SYNC_DEGRADED
            return entries.firstOrNull { it.name == clean } ?: SYNC_DEGRADED
        }
    }
}

enum class ProfileVerificationState {
    STABLE_LKG,
    PROBATION;

    companion object {
        fun fromName(raw: String?): ProfileVerificationState {
            val clean = raw?.trim()?.uppercase(Locale.US) ?: return STABLE_LKG
            return entries.firstOrNull { it.name == clean } ?: STABLE_LKG
        }
    }
}

enum class UsagePostureIntent(val label: String) {
    HANDHELD_COMPACT("Handheld"),
    DESK_TABLET_STAND("Desk / Stand"),
    DOCKED_KEYBOARD("Docked + Keyboard"),
    AUTO_POSTURE("Auto Posture");

    companion object {
        fun fromName(raw: String?): UsagePostureIntent {
            val clean = raw?.trim()?.uppercase(Locale.US) ?: return AUTO_POSTURE
            return entries.firstOrNull { it.name == clean } ?: AUTO_POSTURE
        }
    }
}

enum class PrimaryInputIntent(val label: String) {
    VOICE_FIRST("Voice-First"),
    VOICE_AND_SPEN("Voice + Stylus / S-Pen"),
    TOUCH_AND_KEYBOARD("Touch + Keyboard");

    companion object {
        fun fromName(raw: String?): PrimaryInputIntent {
            val clean = raw?.trim()?.uppercase(Locale.US) ?: return VOICE_FIRST
            return entries.firstOrNull { it.name == clean } ?: VOICE_FIRST
        }
    }
}

enum class RoomAcousticsIntent(val label: String) {
    QUIET_HOME_OFFICE("Quiet Room"),
    STEADY_FAN_HVAC("Steady Fan / HVAC"),
    LIVELY_MULTI_SPEAKER("Noisy / Multi-Speaker");

    companion object {
        fun fromName(raw: String?): RoomAcousticsIntent {
            val clean = raw?.trim()?.uppercase(Locale.US) ?: return QUIET_HOME_OFFICE
            return entries.firstOrNull { it.name == clean } ?: QUIET_HOME_OFFICE
        }
    }
}

data class BlacklistedDeltaEntry(
    val deltaHash: String,
    val expiresAtEpochMs: Long,
    val reason: String = ""
) {
    companion object {
        const val TTL_MS: Long = 14L * 24L * 60L * 60L * 1000L
        const val MAX_ENTRIES: Int = 20
    }
}

@Keep
@IgnoreExtraProperties
data class DeviceProfileParameters(
    val rmsNoiseGateDb: Float = -42.0f,
    val silenceThresholdMs: Long = 3500L,
    val wakeSensitivityThreshold: Float = 0.60f,
    val passiveListeningEnabled: Boolean = true,
    val preferBuiltInMic: Boolean = true,
    val enableLandscapeTwoPane: Boolean = false,
    val enableSPenQuickActions: Boolean = false,
    val floatingPillNormX: Float = 0.50f,
    val floatingPillNormY: Float = 0.25f,
    val overlayScaleFactor: Float = 1.00f
) {
    fun sanitizeFinite(fallbackTarget: HardwareTargetKey = HardwareTargetKey.GENERAL_ANDROID): DeviceProfileParameters {
        val defaults = HardwareProfileModels.defaultParametersFor(fallbackTarget)
        val safeRms = if (rmsNoiseGateDb.isFinite()) rmsNoiseGateDb.coerceIn(-90.0f, 24.0f) else defaults.rmsNoiseGateDb
        val safeSilence = HardwareProfileModels.clampSilenceThresholdMs(silenceThresholdMs)
        val safeWake = if (wakeSensitivityThreshold.isFinite()) {
            wakeSensitivityThreshold.coerceIn(0.40f, 0.98f)
        } else {
            defaults.wakeSensitivityThreshold
        }
        val safePillX = if (floatingPillNormX.isFinite()) floatingPillNormX.coerceIn(0.0f, 1.0f) else defaults.floatingPillNormX
        val safePillY = if (floatingPillNormY.isFinite()) floatingPillNormY.coerceIn(0.0f, 1.0f) else defaults.floatingPillNormY
        val safeScale = if (overlayScaleFactor.isFinite()) overlayScaleFactor.coerceIn(0.75f, 1.50f) else defaults.overlayScaleFactor
        return copy(
            rmsNoiseGateDb = safeRms,
            silenceThresholdMs = safeSilence,
            wakeSensitivityThreshold = safeWake,
            floatingPillNormX = safePillX,
            floatingPillNormY = safePillY,
            overlayScaleFactor = safeScale
        )
    }
}

data class DiagnosticBaselineMetrics(
    val srClientErrorRate: Float = 0.0f,
    val noMatchTimeoutRate: Float = 0.0f,
    val prematureCutoffCount: Int = 0,
    val serviceRestartCount: Int = 0,
    val ambientRmsFloorDb: Float = -48.0f,
    val baselineWakeTriggersPerActiveHour: Float = 4.0f
) {
    fun sanitizeFinite(): DiagnosticBaselineMetrics = copy(
        srClientErrorRate = if (srClientErrorRate.isFinite()) srClientErrorRate.coerceIn(0f, 1f) else 0f,
        noMatchTimeoutRate = if (noMatchTimeoutRate.isFinite()) noMatchTimeoutRate.coerceIn(0f, 1f) else 0f,
        prematureCutoffCount = prematureCutoffCount.coerceAtLeast(0),
        serviceRestartCount = serviceRestartCount.coerceAtLeast(0),
        ambientRmsFloorDb = if (ambientRmsFloorDb.isFinite()) ambientRmsFloorDb.coerceIn(-96f, 24f) else -48f,
        baselineWakeTriggersPerActiveHour = if (baselineWakeTriggersPerActiveHour.isFinite()) {
            baselineWakeTriggersPerActiveHour.coerceIn(0f, 200f)
        } else {
            4.0f
        }
    )
}

data class DeviceProfileEnvelope(
    val profileSchemaVersion: Int = 1,
    val hardwareKey: HardwareTargetKey = HardwareTargetKey.GENERAL_ANDROID,
    val manualHardwareOverride: HardwareTargetKey? = null,
    val profileRevision: Long = 1L,
    val lkgEpochMs: Long = 0L,
    val pendingCloudSync: Boolean = false,
    val lastSyncCheckupStatus: SyncCheckupStatus = SyncCheckupStatus.UNAUTHENTICATED,
    val autonomousTuningEnabled: Boolean = false,
    val hasShownV581OptInCard: Boolean = false,
    val usagePosture: UsagePostureIntent = UsagePostureIntent.AUTO_POSTURE,
    val primaryInputMode: PrimaryInputIntent = PrimaryInputIntent.VOICE_FIRST,
    val roomAcousticsIntent: RoomAcousticsIntent = RoomAcousticsIntent.QUIET_HOME_OFFICE,
    val status: ProfileVerificationState = ProfileVerificationState.STABLE_LKG,
    val activeParameters: DeviceProfileParameters = HardwareProfileModels.defaultParametersFor(HardwareTargetKey.GENERAL_ANDROID),
    val lkgSnapshot: DeviceProfileParameters = HardwareProfileModels.defaultParametersFor(HardwareTargetKey.GENERAL_ANDROID),
    val baselineMetrics: DiagnosticBaselineMetrics = DiagnosticBaselineMetrics(),
    val probationStartedElapsedMs: Long = 0L,
    val probationStartedWallMs: Long = 0L,
    val probationVoiceTurnsCompleted: Int = 0,
    val activeTurnInFlight: Boolean = false,
    val activeWindowMsObserved: Long = 0L,
    val probationWakeTriggerCount: Int = 0,
    val manualMicFallbackTapCount: Int = 0,
    val lastChangeSummary: String = "Hardware baseline active",
    val pendingProbationDeltaHash: String = "",
    val blacklistedDeltas: List<BlacklistedDeltaEntry> = emptyList(),
    val activeAcousticSlot: String = "GENERAL",
    val silentAutoSwapEnabled: Boolean = true,
    val quietSlotConfidence: Float = 0.50f,
    val noisySlotConfidence: Float = 0.50f
) {
    fun sanitizeForPersistence(nowEpochMs: Long = System.currentTimeMillis()): DeviceProfileEnvelope {
        val cleanActive = activeParameters.sanitizeFinite(hardwareKey)
        val cleanLkg = lkgSnapshot.sanitizeFinite(hardwareKey)
        val prunedBlacklist = blacklistedDeltas
            .filter { it.deltaHash.isNotBlank() && it.expiresAtEpochMs > nowEpochMs }
            .takeLast(BlacklistedDeltaEntry.MAX_ENTRIES)
        val safeSlot = AcousticProfileSlot.fromName(activeAcousticSlot).name
        val safeQuietConf = if (quietSlotConfidence.isFinite()) quietSlotConfidence.coerceIn(0.0f, 1.0f) else 0.50f
        val safeNoisyConf = if (noisySlotConfidence.isFinite()) noisySlotConfidence.coerceIn(0.0f, 1.0f) else 0.50f
        return copy(
            profileSchemaVersion = profileSchemaVersion.coerceIn(1, 10),
            profileRevision = profileRevision.coerceAtLeast(0L),
            lkgEpochMs = lkgEpochMs.coerceAtLeast(0L),
            activeParameters = cleanActive,
            lkgSnapshot = cleanLkg,
            baselineMetrics = baselineMetrics.sanitizeFinite(),
            probationVoiceTurnsCompleted = probationVoiceTurnsCompleted.coerceAtLeast(0),
            activeWindowMsObserved = activeWindowMsObserved.coerceAtLeast(0L),
            probationWakeTriggerCount = probationWakeTriggerCount.coerceAtLeast(0),
            manualMicFallbackTapCount = manualMicFallbackTapCount.coerceAtLeast(0),
            blacklistedDeltas = prunedBlacklist,
            activeAcousticSlot = safeSlot,
            quietSlotConfidence = safeQuietConf,
            noisySlotConfidence = safeNoisyConf
        )
    }

    /**
     * Converts the Last Known Good (`lkgSnapshot`) profile into the exact 1:1 Firestore write map
     * validated by `isValidDeviceProfileDoc` in `/firestore.rules`.
     */
    fun toFirestoreWriteMap(
        userId: String,
        nowEpochMs: Long = System.currentTimeMillis(),
        serverTimestampValue: Any = FieldValue.serverTimestamp()
    ): Map<String, Any> {
        val sanitized = sanitizeForPersistence(nowEpochMs)
        val lkg = sanitized.lkgSnapshot
        return linkedMapOf(
            "userId" to userId,
            "hardwareKey" to sanitized.hardwareKey.name,
            "profileSchemaVersion" to sanitized.profileSchemaVersion,
            "profileRevision" to sanitized.profileRevision,
            "lkgEpochMs" to sanitized.lkgEpochMs,
            "autonomousTuningEnabled" to sanitized.autonomousTuningEnabled,
            "usagePosture" to sanitized.usagePosture.name,
            "primaryInputMode" to sanitized.primaryInputMode.name,
            "roomAcousticsIntent" to sanitized.roomAcousticsIntent.name,
            "rmsNoiseGateDb" to lkg.rmsNoiseGateDb.toDouble(),
            "silenceThresholdMs" to lkg.silenceThresholdMs,
            "wakeSensitivityThreshold" to lkg.wakeSensitivityThreshold.toDouble(),
            "passiveListeningEnabled" to lkg.passiveListeningEnabled,
            "preferBuiltInMic" to lkg.preferBuiltInMic,
            "enableLandscapeTwoPane" to lkg.enableLandscapeTwoPane,
            "enableSPenQuickActions" to lkg.enableSPenQuickActions,
            "floatingPillNormX" to lkg.floatingPillNormX.toDouble(),
            "floatingPillNormY" to lkg.floatingPillNormY.toDouble(),
            "overlayScaleFactor" to lkg.overlayScaleFactor.toDouble(),
            "activeAcousticSlot" to sanitized.activeAcousticSlot,
            "silentAutoSwapEnabled" to sanitized.silentAutoSwapEnabled,
            "quietSlotConfidence" to sanitized.quietSlotConfidence.toDouble(),
            "noisySlotConfidence" to sanitized.noisySlotConfidence.toDouble(),
            "blacklistedDeltaHashes" to sanitized.blacklistedDeltas.map { it.deltaHash }.takeLast(BlacklistedDeltaEntry.MAX_ENTRIES),
            "updatedAtMs" to nowEpochMs.coerceAtLeast(0L),
            "updatedAt" to serverTimestampValue
        )
    }
}

data class EnvelopeDecodeOutcome(
    val envelope: DeviceProfileEnvelope,
    val recoveredFromCorruptJson: Boolean,
    val errorSummary: String? = null
)

object HardwareProfileModels {
    const val MIN_SILENCE_FLOOR_MS: Long = 1500L
    const val MAX_SILENCE_CEILING_MS: Long = 15000L

    val FIRESTORE_ALLOWED_KEYS: Set<String> = linkedSetOf(
        "userId",
        "hardwareKey",
        "profileSchemaVersion",
        "profileRevision",
        "lkgEpochMs",
        "autonomousTuningEnabled",
        "usagePosture",
        "primaryInputMode",
        "roomAcousticsIntent",
        "rmsNoiseGateDb",
        "silenceThresholdMs",
        "wakeSensitivityThreshold",
        "passiveListeningEnabled",
        "preferBuiltInMic",
        "enableLandscapeTwoPane",
        "enableSPenQuickActions",
        "floatingPillNormX",
        "floatingPillNormY",
        "overlayScaleFactor",
        "activeAcousticSlot",
        "silentAutoSwapEnabled",
        "quietSlotConfidence",
        "noisySlotConfidence",
        "blacklistedDeltaHashes",
        "updatedAtMs",
        "updatedAt"
    )

    private val strictJson = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    fun clampSilenceThresholdMs(ms: Long): Long {
        if (ms <= 0L) return 0L
        return ms.coerceIn(MIN_SILENCE_FLOOR_MS, MAX_SILENCE_CEILING_MS)
    }

    fun defaultParametersFor(target: HardwareTargetKey): DeviceProfileParameters = when (target) {
        HardwareTargetKey.SAMSUNG_SM_N981U -> DeviceProfileParameters(
            rmsNoiseGateDb = -42.0f,
            silenceThresholdMs = 3500L,
            wakeSensitivityThreshold = 0.60f,
            passiveListeningEnabled = true,
            preferBuiltInMic = true,
            enableLandscapeTwoPane = false,
            enableSPenQuickActions = true,
            floatingPillNormX = 0.50f,
            floatingPillNormY = 0.25f,
            overlayScaleFactor = 1.00f
        )
        HardwareTargetKey.LENOVO_TB336FU -> DeviceProfileParameters(
            rmsNoiseGateDb = -40.0f,
            silenceThresholdMs = 4000L,
            wakeSensitivityThreshold = 0.58f,
            passiveListeningEnabled = true,
            preferBuiltInMic = true,
            enableLandscapeTwoPane = true,
            enableSPenQuickActions = false,
            floatingPillNormX = 0.82f,
            floatingPillNormY = 0.18f,
            overlayScaleFactor = 1.08f
        )
        HardwareTargetKey.GENERAL_ANDROID -> DeviceProfileParameters(
            rmsNoiseGateDb = -42.0f,
            silenceThresholdMs = 3500L,
            wakeSensitivityThreshold = 0.60f,
            passiveListeningEnabled = true,
            preferBuiltInMic = true,
            enableLandscapeTwoPane = false,
            enableSPenQuickActions = false,
            floatingPillNormX = 0.50f,
            floatingPillNormY = 0.25f,
            overlayScaleFactor = 1.00f
        )
    }

    fun defaultEnvelopeFor(target: HardwareTargetKey): DeviceProfileEnvelope {
        val params = defaultParametersFor(target)
        val defaultPosture = when (target) {
            HardwareTargetKey.LENOVO_TB336FU -> UsagePostureIntent.DESK_TABLET_STAND
            HardwareTargetKey.SAMSUNG_SM_N981U -> UsagePostureIntent.HANDHELD_COMPACT
            HardwareTargetKey.GENERAL_ANDROID -> UsagePostureIntent.AUTO_POSTURE
        }
        val defaultInput = when (target) {
            HardwareTargetKey.SAMSUNG_SM_N981U -> PrimaryInputIntent.VOICE_AND_SPEN
            else -> PrimaryInputIntent.VOICE_FIRST
        }
        return DeviceProfileEnvelope(
            hardwareKey = target,
            usagePosture = defaultPosture,
            primaryInputMode = defaultInput,
            activeParameters = params,
            lkgSnapshot = params
        )
    }

    fun computeDeltaHash(previous: DeviceProfileParameters, candidate: DeviceProfileParameters): String {
        val canonical = buildString {
            append("rms=").append((candidate.rmsNoiseGateDb * 2f).roundToInt())
            append("|sil=").append((candidate.silenceThresholdMs / 100L) * 100L)
            append("|wake=").append((candidate.wakeSensitivityThreshold * 100f).roundToInt())
            append("|fromRms=").append((previous.rmsNoiseGateDb * 2f).roundToInt())
            append("|fromSil=").append((previous.silenceThresholdMs / 100L) * 100L)
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return "delta_" + digest.take(8).joinToString("") { "%02x".format(it) }
    }

    fun encodeEnvelopeToJson(envelope: DeviceProfileEnvelope): String {
        val clean = envelope.sanitizeForPersistence()
        val obj = buildJsonObject {
            put("profileSchemaVersion", JsonPrimitive(clean.profileSchemaVersion))
            put("hardwareKey", JsonPrimitive(clean.hardwareKey.name))
            if (clean.manualHardwareOverride != null) {
                put("manualHardwareOverride", JsonPrimitive(clean.manualHardwareOverride.name))
            }
            put("profileRevision", JsonPrimitive(clean.profileRevision))
            put("lkgEpochMs", JsonPrimitive(clean.lkgEpochMs))
            put("pendingCloudSync", JsonPrimitive(clean.pendingCloudSync))
            put("lastSyncCheckupStatus", JsonPrimitive(clean.lastSyncCheckupStatus.name))
            put("autonomousTuningEnabled", JsonPrimitive(clean.autonomousTuningEnabled))
            put("hasShownV581OptInCard", JsonPrimitive(clean.hasShownV581OptInCard))
            put("usagePosture", JsonPrimitive(clean.usagePosture.name))
            put("primaryInputMode", JsonPrimitive(clean.primaryInputMode.name))
            put("roomAcousticsIntent", JsonPrimitive(clean.roomAcousticsIntent.name))
            put("status", JsonPrimitive(clean.status.name))
            put("activeParameters", encodeParamsJson(clean.activeParameters))
            put("lkgSnapshot", encodeParamsJson(clean.lkgSnapshot))
            put("probationStartedElapsedMs", JsonPrimitive(clean.probationStartedElapsedMs))
            put("probationStartedWallMs", JsonPrimitive(clean.probationStartedWallMs))
            put("probationVoiceTurnsCompleted", JsonPrimitive(clean.probationVoiceTurnsCompleted))
            put("activeTurnInFlight", JsonPrimitive(clean.activeTurnInFlight))
            put("activeWindowMsObserved", JsonPrimitive(clean.activeWindowMsObserved))
            put("probationWakeTriggerCount", JsonPrimitive(clean.probationWakeTriggerCount))
            put("manualMicFallbackTapCount", JsonPrimitive(clean.manualMicFallbackTapCount))
            put("lastChangeSummary", JsonPrimitive(clean.lastChangeSummary))
            put("pendingProbationDeltaHash", JsonPrimitive(clean.pendingProbationDeltaHash))
            put("activeAcousticSlot", JsonPrimitive(clean.activeAcousticSlot))
            put("silentAutoSwapEnabled", JsonPrimitive(clean.silentAutoSwapEnabled))
            put("quietSlotConfidence", JsonPrimitive(clean.quietSlotConfidence))
            put("noisySlotConfidence", JsonPrimitive(clean.noisySlotConfidence))
            put(
                "blacklistedDeltas",
                buildJsonArray {
                    clean.blacklistedDeltas.forEach { entry ->
                        add(
                            buildJsonObject {
                                put("deltaHash", JsonPrimitive(entry.deltaHash))
                                put("expiresAtEpochMs", JsonPrimitive(entry.expiresAtEpochMs))
                                put("reason", JsonPrimitive(entry.reason))
                            }
                        )
                    }
                }
            )
        }
        return obj.toString()
    }

    /**
     * Precision Fix #2: Wraps DataStore JSON decoding in an explicit [SerializationException]
     * (and general [Throwable]) fallback to clean hardware defaults so corrupt or truncated
     * DataStore JSON never boot-loops the foreground service or application startup.
     */
    fun decodeEnvelopeSafely(
        rawJson: String?,
        fallbackKey: HardwareTargetKey,
        nowEpochMs: Long = System.currentTimeMillis()
    ): EnvelopeDecodeOutcome {
        if (rawJson.isNullOrBlank()) {
            return EnvelopeDecodeOutcome(
                envelope = defaultEnvelopeFor(fallbackKey),
                recoveredFromCorruptJson = false
            )
        }
        return try {
            val root = strictJson.parseToJsonElement(rawJson).jsonObject
            val resolvedKey = HardwareTargetKey.fromNameOrNull(root["hardwareKey"]?.jsonPrimitive?.content)
                ?: fallbackKey
            val defaults = defaultParametersFor(resolvedKey)
            val activeObj = root["activeParameters"]?.jsonObject
            val lkgObj = root["lkgSnapshot"]?.jsonObject
            val blacklistArr = root["blacklistedDeltas"] as? JsonArray
            val parsedBlacklist = blacklistArr?.mapNotNull { el ->
                val item = el as? JsonObject ?: return@mapNotNull null
                val hash = item["deltaHash"]?.jsonPrimitive?.content?.trim().orEmpty()
                val exp = item["expiresAtEpochMs"]?.jsonPrimitive?.longOrNull ?: 0L
                val reason = item["reason"]?.jsonPrimitive?.content.orEmpty()
                if (hash.isNotEmpty() && exp > nowEpochMs) BlacklistedDeltaEntry(hash, exp, reason) else null
            }.orEmpty()

            val decoded = DeviceProfileEnvelope(
                profileSchemaVersion = root["profileSchemaVersion"]?.jsonPrimitive?.intOrNull ?: 1,
                hardwareKey = resolvedKey,
                manualHardwareOverride = HardwareTargetKey.fromNameOrNull(
                    root["manualHardwareOverride"]?.jsonPrimitive?.content
                ),
                profileRevision = root["profileRevision"]?.jsonPrimitive?.longOrNull ?: 1L,
                lkgEpochMs = root["lkgEpochMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                pendingCloudSync = root["pendingCloudSync"]?.jsonPrimitive?.booleanOrNull ?: false,
                lastSyncCheckupStatus = SyncCheckupStatus.fromName(
                    root["lastSyncCheckupStatus"]?.jsonPrimitive?.content
                ),
                autonomousTuningEnabled = root["autonomousTuningEnabled"]?.jsonPrimitive?.booleanOrNull ?: false,
                hasShownV581OptInCard = root["hasShownV581OptInCard"]?.jsonPrimitive?.booleanOrNull ?: false,
                usagePosture = UsagePostureIntent.fromName(root["usagePosture"]?.jsonPrimitive?.content),
                primaryInputMode = PrimaryInputIntent.fromName(root["primaryInputMode"]?.jsonPrimitive?.content),
                roomAcousticsIntent = RoomAcousticsIntent.fromName(root["roomAcousticsIntent"]?.jsonPrimitive?.content),
                status = ProfileVerificationState.fromName(root["status"]?.jsonPrimitive?.content),
                activeParameters = decodeParamsJson(activeObj, defaults).sanitizeFinite(resolvedKey),
                lkgSnapshot = decodeParamsJson(lkgObj, defaults).sanitizeFinite(resolvedKey),
                probationStartedElapsedMs = root["probationStartedElapsedMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                probationStartedWallMs = root["probationStartedWallMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                probationVoiceTurnsCompleted = root["probationVoiceTurnsCompleted"]?.jsonPrimitive?.intOrNull ?: 0,
                activeTurnInFlight = root["activeTurnInFlight"]?.jsonPrimitive?.booleanOrNull ?: false,
                activeWindowMsObserved = root["activeWindowMsObserved"]?.jsonPrimitive?.longOrNull ?: 0L,
                probationWakeTriggerCount = root["probationWakeTriggerCount"]?.jsonPrimitive?.intOrNull ?: 0,
                manualMicFallbackTapCount = root["manualMicFallbackTapCount"]?.jsonPrimitive?.intOrNull ?: 0,
                lastChangeSummary = root["lastChangeSummary"]?.jsonPrimitive?.content ?: "Hardware baseline active",
                pendingProbationDeltaHash = root["pendingProbationDeltaHash"]?.jsonPrimitive?.content.orEmpty(),
                blacklistedDeltas = parsedBlacklist,
                activeAcousticSlot = AcousticProfileSlot.fromName(root["activeAcousticSlot"]?.jsonPrimitive?.content).name,
                silentAutoSwapEnabled = root["silentAutoSwapEnabled"]?.jsonPrimitive?.booleanOrNull ?: true,
                quietSlotConfidence = root["quietSlotConfidence"]?.jsonPrimitive?.floatOrNull ?: 0.50f,
                noisySlotConfidence = root["noisySlotConfidence"]?.jsonPrimitive?.floatOrNull ?: 0.50f
            ).sanitizeForPersistence(nowEpochMs)
            EnvelopeDecodeOutcome(envelope = decoded, recoveredFromCorruptJson = false)
        } catch (se: SerializationException) {
            EnvelopeDecodeOutcome(
                envelope = defaultEnvelopeFor(fallbackKey),
                recoveredFromCorruptJson = true,
                errorSummary = "SerializationException: ${se.message}"
            )
        } catch (t: Throwable) {
            EnvelopeDecodeOutcome(
                envelope = defaultEnvelopeFor(fallbackKey),
                recoveredFromCorruptJson = true,
                errorSummary = "${t.javaClass.simpleName}: ${t.message}"
            )
        }
    }

    fun fromFirestoreMap(
        data: Map<String, Any?>,
        fallbackKey: HardwareTargetKey,
        nowEpochMs: Long = System.currentTimeMillis()
    ): DeviceProfileEnvelope {
        val resolvedKey = HardwareTargetKey.fromNameOrNull(data["hardwareKey"] as? String) ?: fallbackKey
        val defaults = defaultParametersFor(resolvedKey)
        val params = DeviceProfileParameters(
            rmsNoiseGateDb = (data["rmsNoiseGateDb"] as? Number)?.toFloat() ?: defaults.rmsNoiseGateDb,
            silenceThresholdMs = (data["silenceThresholdMs"] as? Number)?.toLong() ?: defaults.silenceThresholdMs,
            wakeSensitivityThreshold = (data["wakeSensitivityThreshold"] as? Number)?.toFloat()
                ?: defaults.wakeSensitivityThreshold,
            passiveListeningEnabled = (data["passiveListeningEnabled"] as? Boolean) ?: defaults.passiveListeningEnabled,
            preferBuiltInMic = (data["preferBuiltInMic"] as? Boolean) ?: defaults.preferBuiltInMic,
            enableLandscapeTwoPane = (data["enableLandscapeTwoPane"] as? Boolean) ?: defaults.enableLandscapeTwoPane,
            enableSPenQuickActions = (data["enableSPenQuickActions"] as? Boolean) ?: defaults.enableSPenQuickActions,
            floatingPillNormX = (data["floatingPillNormX"] as? Number)?.toFloat() ?: defaults.floatingPillNormX,
            floatingPillNormY = (data["floatingPillNormY"] as? Number)?.toFloat() ?: defaults.floatingPillNormY,
            overlayScaleFactor = (data["overlayScaleFactor"] as? Number)?.toFloat() ?: defaults.overlayScaleFactor
        ).sanitizeFinite(resolvedKey)

        val remoteHashes = (data["blacklistedDeltaHashes"] as? List<*>)
            ?.mapNotNull { it as? String }
            ?.filter { it.isNotBlank() }
            .orEmpty()
            .takeLast(BlacklistedDeltaEntry.MAX_ENTRIES)
            .map { hash ->
                BlacklistedDeltaEntry(
                    deltaHash = hash,
                    expiresAtEpochMs = nowEpochMs + BlacklistedDeltaEntry.TTL_MS,
                    reason = "Hydrated from cloud LKG"
                )
            }

        val updatedAtEpoch = (data["updatedAtMs"] as? Number)?.toLong()
            ?: (data["updatedAt"] as? Timestamp)?.toDate()?.time
            ?: 0L

        return DeviceProfileEnvelope(
            profileSchemaVersion = (data["profileSchemaVersion"] as? Number)?.toInt() ?: 1,
            hardwareKey = resolvedKey,
            profileRevision = (data["profileRevision"] as? Number)?.toLong() ?: 1L,
            lkgEpochMs = (data["lkgEpochMs"] as? Number)?.toLong() ?: updatedAtEpoch,
            pendingCloudSync = false,
            lastSyncCheckupStatus = SyncCheckupStatus.SYNC_VERIFIED,
            autonomousTuningEnabled = (data["autonomousTuningEnabled"] as? Boolean) ?: false,
            hasShownV581OptInCard = true,
            usagePosture = UsagePostureIntent.fromName(data["usagePosture"] as? String),
            primaryInputMode = PrimaryInputIntent.fromName(data["primaryInputMode"] as? String),
            roomAcousticsIntent = RoomAcousticsIntent.fromName(data["roomAcousticsIntent"] as? String),
            status = ProfileVerificationState.STABLE_LKG,
            activeParameters = params,
            lkgSnapshot = params,
            lastChangeSummary = "Synced from Cloud LKG",
            blacklistedDeltas = remoteHashes,
            activeAcousticSlot = AcousticProfileSlot.fromName(data["activeAcousticSlot"] as? String).name,
            silentAutoSwapEnabled = (data["silentAutoSwapEnabled"] as? Boolean) ?: true,
            quietSlotConfidence = (data["quietSlotConfidence"] as? Number)?.toFloat() ?: 0.50f,
            noisySlotConfidence = (data["noisySlotConfidence"] as? Number)?.toFloat() ?: 0.50f
        ).sanitizeForPersistence(nowEpochMs)
    }

    private fun encodeParamsJson(p: DeviceProfileParameters): JsonObject = buildJsonObject {
        put("rmsNoiseGateDb", JsonPrimitive(p.rmsNoiseGateDb))
        put("silenceThresholdMs", JsonPrimitive(p.silenceThresholdMs))
        put("wakeSensitivityThreshold", JsonPrimitive(p.wakeSensitivityThreshold))
        put("passiveListeningEnabled", JsonPrimitive(p.passiveListeningEnabled))
        put("preferBuiltInMic", JsonPrimitive(p.preferBuiltInMic))
        put("enableLandscapeTwoPane", JsonPrimitive(p.enableLandscapeTwoPane))
        put("enableSPenQuickActions", JsonPrimitive(p.enableSPenQuickActions))
        put("floatingPillNormX", JsonPrimitive(p.floatingPillNormX))
        put("floatingPillNormY", JsonPrimitive(p.floatingPillNormY))
        put("overlayScaleFactor", JsonPrimitive(p.overlayScaleFactor))
    }

    private fun decodeParamsJson(obj: JsonObject?, defaults: DeviceProfileParameters): DeviceProfileParameters {
        if (obj == null) return defaults
        return DeviceProfileParameters(
            rmsNoiseGateDb = obj["rmsNoiseGateDb"]?.jsonPrimitive?.floatOrNull
                ?: obj["rmsNoiseGateDb"]?.jsonPrimitive?.doubleOrNull?.toFloat()
                ?: defaults.rmsNoiseGateDb,
            silenceThresholdMs = obj["silenceThresholdMs"]?.jsonPrimitive?.longOrNull ?: defaults.silenceThresholdMs,
            wakeSensitivityThreshold = obj["wakeSensitivityThreshold"]?.jsonPrimitive?.floatOrNull
                ?: obj["wakeSensitivityThreshold"]?.jsonPrimitive?.doubleOrNull?.toFloat()
                ?: defaults.wakeSensitivityThreshold,
            passiveListeningEnabled = obj["passiveListeningEnabled"]?.jsonPrimitive?.booleanOrNull
                ?: defaults.passiveListeningEnabled,
            preferBuiltInMic = obj["preferBuiltInMic"]?.jsonPrimitive?.booleanOrNull ?: defaults.preferBuiltInMic,
            enableLandscapeTwoPane = obj["enableLandscapeTwoPane"]?.jsonPrimitive?.booleanOrNull
                ?: defaults.enableLandscapeTwoPane,
            enableSPenQuickActions = obj["enableSPenQuickActions"]?.jsonPrimitive?.booleanOrNull
                ?: defaults.enableSPenQuickActions,
            floatingPillNormX = obj["floatingPillNormX"]?.jsonPrimitive?.floatOrNull ?: defaults.floatingPillNormX,
            floatingPillNormY = obj["floatingPillNormY"]?.jsonPrimitive?.floatOrNull ?: defaults.floatingPillNormY,
            overlayScaleFactor = obj["overlayScaleFactor"]?.jsonPrimitive?.floatOrNull ?: defaults.overlayScaleFactor
        )
    }
}
