package com.example.profile

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.Locale

/**
 * Isolated 4-Slot Acoustic Profile Vault slots per physical hardware target
 * (`SAMSUNG_SM_N981U`, `LENOVO_TB336FU`, and `GENERAL_ANDROID`).
 */
enum class AcousticProfileSlot(
    val shortBadge: String,
    val displayName: String,
    val subtitle: String,
    val isImmutableBaseline: Boolean = false
) {
    GENERAL(
        shortBadge = "GEN",
        displayName = "General",
        subtitle = "Immutable factory-safe reference baseline",
        isImmutableBaseline = true
    ),
    AUTO_QUIET(
        shortBadge = "QUIET",
        displayName = "Auto-Quiet",
        subtitle = "Wake-managed <38 dB eq • Soft & far-field sensitivity (48–65%)"
    ),
    AUTO_NOISY(
        shortBadge = "NOISY",
        displayName = "Auto-Noisy",
        subtitle = "Wake-managed 42–72 dB eq • High SNR gate & firm floor (70–92%)"
    ),
    DEVELOPER(
        shortBadge = "DEV",
        displayName = "Developer",
        subtitle = "Explicit manual sandbox • Clone templates & promote verified curves"
    );

    companion object {
        fun fromName(raw: String?, defaultSlot: AcousticProfileSlot = GENERAL): AcousticProfileSlot {
            val clean = raw?.trim()?.uppercase(Locale.US) ?: return defaultSlot
            return entries.firstOrNull { it.name == clean } ?: defaultSlot
        }
    }
}

enum class AcousticOperatingZone(val label: String) {
    ZONE_A_IN_BAND("Zone A • In-Band Micro-Drift"),
    ZONE_B_HYSTERESIS_DEADBAND("Zone B • 38–42 dB Deadband"),
    ZONE_C_CROSS_BOUNDARY("Zone C • Cross-Boundary Shift")
}

data class AcousticSlotConfig(
    val slot: AcousticProfileSlot,
    val wakeSensitivity: Float,
    val rmsNoiseGateDb: Float,
    val snrDeltaDb: Float,
    val minFloorClampEqDb: Float,
    val maxFloorClampEqDb: Float,
    val silenceThresholdMs: Long,
    val calibrationConfidence: Float,
    val sampleDurationMs: Long = 0L,
    val baselineVarianceDb: Float = 0.0f,
    val lastCalibratedEpochMs: Long = 0L
) {
    fun sanitizeForSlot(hardwareKey: HardwareTargetKey): AcousticSlotConfig {
        if (slot == AcousticProfileSlot.GENERAL) {
            return AcousticVaultDefaults.factoryGeneralSlot(hardwareKey)
        }
        val fallback = AcousticVaultDefaults.defaultSlotFor(hardwareKey, slot)
        val clampedSens = when (slot) {
            AcousticProfileSlot.GENERAL -> fallback.wakeSensitivity
            AcousticProfileSlot.AUTO_QUIET -> if (wakeSensitivity.isFinite()) wakeSensitivity.coerceIn(0.48f, 0.65f) else fallback.wakeSensitivity
            AcousticProfileSlot.AUTO_NOISY -> if (wakeSensitivity.isFinite()) wakeSensitivity.coerceIn(0.70f, 0.92f) else fallback.wakeSensitivity
            AcousticProfileSlot.DEVELOPER -> if (wakeSensitivity.isFinite()) wakeSensitivity.coerceIn(0.40f, 0.98f) else fallback.wakeSensitivity
        }
        val safeGate = if (rmsNoiseGateDb.isFinite()) rmsNoiseGateDb.coerceIn(-85.0f, -12.0f) else fallback.rmsNoiseGateDb
        val safeSnr = when (slot) {
            AcousticProfileSlot.AUTO_NOISY -> if (snrDeltaDb.isFinite()) snrDeltaDb.coerceIn(10.5f, 22.0f) else fallback.snrDeltaDb
            AcousticProfileSlot.AUTO_QUIET -> if (snrDeltaDb.isFinite()) snrDeltaDb.coerceIn(5.0f, 12.0f) else fallback.snrDeltaDb
            else -> if (snrDeltaDb.isFinite()) snrDeltaDb.coerceIn(4.0f, 24.0f) else fallback.snrDeltaDb
        }
        val safeMinClamp = if (minFloorClampEqDb.isFinite()) minFloorClampEqDb.coerceIn(18.0f, 70.0f) else fallback.minFloorClampEqDb
        val safeMaxClamp = if (maxFloorClampEqDb.isFinite()) {
            maxFloorClampEqDb.coerceIn(safeMinClamp + 2.0f, 82.0f)
        } else {
            fallback.maxFloorClampEqDb.coerceAtLeast(safeMinClamp + 2.0f)
        }
        val safeSilence = HardwareProfileModels.clampSilenceThresholdMs(silenceThresholdMs)
        val safeConf = if (calibrationConfidence.isFinite()) calibrationConfidence.coerceIn(0.0f, 1.0f) else fallback.calibrationConfidence
        return copy(
            wakeSensitivity = clampedSens,
            rmsNoiseGateDb = safeGate,
            snrDeltaDb = safeSnr,
            minFloorClampEqDb = safeMinClamp,
            maxFloorClampEqDb = safeMaxClamp,
            silenceThresholdMs = safeSilence,
            calibrationConfidence = safeConf,
            sampleDurationMs = sampleDurationMs.coerceAtLeast(0L),
            baselineVarianceDb = if (baselineVarianceDb.isFinite()) baselineVarianceDb.coerceIn(0f, 40f) else 0f,
            lastCalibratedEpochMs = lastCalibratedEpochMs.coerceAtLeast(0L)
        )
    }
}

data class DeviceAcousticVault(
    val hardwareKey: HardwareTargetKey = HardwareTargetKey.GENERAL_ANDROID,
    val activeSlot: AcousticProfileSlot = AcousticProfileSlot.GENERAL,
    val silentAutoSwapEnabled: Boolean = true,
    val autoSwitchingArmed: Boolean = true,
    val generalSlot: AcousticSlotConfig = AcousticVaultDefaults.factoryGeneralSlot(HardwareTargetKey.GENERAL_ANDROID),
    val autoQuietSlot: AcousticSlotConfig = AcousticVaultDefaults.defaultSlotFor(HardwareTargetKey.GENERAL_ANDROID, AcousticProfileSlot.AUTO_QUIET),
    val autoNoisySlot: AcousticSlotConfig = AcousticVaultDefaults.defaultSlotFor(HardwareTargetKey.GENERAL_ANDROID, AcousticProfileSlot.AUTO_NOISY),
    val developerSlot: AcousticSlotConfig = AcousticVaultDefaults.defaultSlotFor(HardwareTargetKey.GENERAL_ANDROID, AcousticProfileSlot.DEVELOPER)
) {
    fun configFor(slot: AcousticProfileSlot): AcousticSlotConfig = when (slot) {
        AcousticProfileSlot.GENERAL -> AcousticVaultDefaults.factoryGeneralSlot(hardwareKey)
        AcousticProfileSlot.AUTO_QUIET -> autoQuietSlot.sanitizeForSlot(hardwareKey)
        AcousticProfileSlot.AUTO_NOISY -> autoNoisySlot.sanitizeForSlot(hardwareKey)
        AcousticProfileSlot.DEVELOPER -> developerSlot.sanitizeForSlot(hardwareKey)
    }

    fun isDualAutoConfidenceVerified(minConfidence: Float = AcousticVaultDefaults.CONFIDENCE_GATE_THRESHOLD): Boolean {
        return autoQuietSlot.calibrationConfidence >= minConfidence &&
            autoNoisySlot.calibrationConfidence >= minConfidence
    }

    fun sanitize(): DeviceAcousticVault = copy(
        generalSlot = AcousticVaultDefaults.factoryGeneralSlot(hardwareKey),
        autoQuietSlot = autoQuietSlot.copy(slot = AcousticProfileSlot.AUTO_QUIET).sanitizeForSlot(hardwareKey),
        autoNoisySlot = autoNoisySlot.copy(slot = AcousticProfileSlot.AUTO_NOISY).sanitizeForSlot(hardwareKey),
        developerSlot = developerSlot.copy(slot = AcousticProfileSlot.DEVELOPER).sanitizeForSlot(hardwareKey)
    )
}

sealed interface InChatAcousticWarningBannerState {
    val eventId: Long
    val message: String
    val createdAtMs: Long

    data class AutoSwapNotice(
        override val eventId: Long,
        val fromSlot: AcousticProfileSlot,
        val toSlot: AcousticProfileSlot,
        override val message: String,
        val autoDismissMs: Long = 4_000L,
        override val createdAtMs: Long = System.currentTimeMillis()
    ) : InChatAcousticWarningBannerState

    data class LowConfidenceWarning(
        override val eventId: Long,
        val targetSlot: AcousticProfileSlot,
        val currentConfidence: Float,
        override val message: String,
        val pinned: Boolean = true,
        override val createdAtMs: Long = System.currentTimeMillis()
    ) : InChatAcousticWarningBannerState
}

enum class ModeDiagnosticEventType(val badge: String) {
    PHRASE_TRIGGERED("TRIGGER"),
    NEAR_MISS_80_95("NEAR-MISS 80–95%"),
    AUDIO_FOCUS_INTERRUPTION("FOCUS-LOSS"),
    AUDIO_ROUTE_INTERRUPTION("ROUTE-SWAP"),
    ZERO_AMPLITUDE_STALL("ZERO-AMP STALL")
}

data class ModeTaggedDiagnosticEntry(
    val id: Long,
    val timestampMs: Long,
    val activeSlot: AcousticProfileSlot,
    val eventType: ModeDiagnosticEventType,
    val phrase: String = "",
    val confidenceScore: Float = 0f,
    val threshold: Float = 0f,
    val rollingRmsEqDb: Float = 32f,
    val detail: String = ""
)

data class PhraseModeUsageStat(
    val phrase: String,
    val totalTriggers: Int = 0,
    val lastUsedEpochMs: Long = 0L,
    val rollingConfidenceAvg: Float = 0f,
    val nearMissCount80To95: Int = 0,
    val triggersBySlot: Map<AcousticProfileSlot, Int> = emptyMap(),
    val nearMissesBySlot: Map<AcousticProfileSlot, Int> = emptyMap()
)

data class LiveAcousticTelemetrySnapshot(
    val instantaneousVoiceEqDb: Float = 28.0f,
    val peakVoiceEqDb: Float = 28.0f,
    val rollingP20AmbientEqDb: Float = 30.0f,
    val driftedFloorEqDb: Float = 30.0f,
    val activeZone: AcousticOperatingZone = AcousticOperatingZone.ZONE_A_IN_BAND,
    val activeSlot: AcousticProfileSlot = AcousticProfileSlot.GENERAL,
    val effectiveSensitivity: Float = 0.60f,
    val effectiveNoiseGateDbfs: Float = -42.0f,
    val isSensitivityRescueActive: Boolean = false,
    val quietDurationInNoisyModeMs: Long = 0L,
    val sustainedCrossBoundaryMs: Long = 0L
)

data class TimedWakeCueQuickAction(
    val id: String,
    val label: String,
    val promptText: String,
    val frequencyCount: Int = 0
)

data class TimedWakeCueCardState(
    val eventId: Long,
    val matchedWakePhrase: String,
    val targetChatId: Long,
    val targetChatTitle: String,
    val activeSlot: AcousticProfileSlot,
    val isSensitivityRescueActive: Boolean,
    val quickActions: List<TimedWakeCueQuickAction>,
    val durationMs: Long = 3_500L,
    val startedAtEpochMs: Long = System.currentTimeMillis()
)

object AcousticVaultDefaults {
    const val CONFIDENCE_GATE_THRESHOLD: Float = 0.75f
    const val QUIET_UPPER_BOUND_EQ_DB: Float = 38.0f
    const val NOISY_LOWER_BOUND_EQ_DB: Float = 42.0f
    const val NOISY_UPPER_CLAMP_EQ_DB: Float = 72.0f
    const val TAU_ATTACK_MS: Double = 11_000.0 // 10–12s slow attack so spoken sentences never spoof a noisy room
    const val TAU_RELEASE_MS: Double = 3_500.0 // 3–4s fast release when fan turns off
    const val SENSITIVITY_RESCUE_HOLD_MS: Long = 30_000L // 30s quiet hold while in AUTO_NOISY
    const val MANUAL_PROMPT_HOLD_MS: Long = 12_000L // 12s sustained cross-boundary hold
    const val MANUAL_PROMPT_COOLDOWN_MS: Long = 15L * 60L * 1000L // 15-minute anti-nag cooldown
    const val TIMED_WAKE_CUE_DURATION_MS: Long = 3_500L // 3.5s wake-up cue card countdown
    const val AUTO_SWAP_BANNER_DISMISS_MS: Long = 4_000L // 4s auto-dismiss for chat swap notices

    fun factoryGeneralSlot(target: HardwareTargetKey): AcousticSlotConfig {
        val base = HardwareProfileModels.defaultParametersFor(target)
        return AcousticSlotConfig(
            slot = AcousticProfileSlot.GENERAL,
            wakeSensitivity = base.wakeSensitivityThreshold,
            rmsNoiseGateDb = base.rmsNoiseGateDb,
            snrDeltaDb = if (target == HardwareTargetKey.LENOVO_TB336FU) 8.5f else 9.0f,
            minFloorClampEqDb = 24.0f,
            maxFloorClampEqDb = 48.0f,
            silenceThresholdMs = base.silenceThresholdMs,
            calibrationConfidence = 1.0f
        )
    }

    fun defaultSlotFor(target: HardwareTargetKey, slot: AcousticProfileSlot): AcousticSlotConfig {
        val base = HardwareProfileModels.defaultParametersFor(target)
        return when (slot) {
            AcousticProfileSlot.GENERAL -> factoryGeneralSlot(target)
            AcousticProfileSlot.AUTO_QUIET -> AcousticSlotConfig(
                slot = AcousticProfileSlot.AUTO_QUIET,
                wakeSensitivity = if (target == HardwareTargetKey.LENOVO_TB336FU) 0.52f else 0.54f,
                rmsNoiseGateDb = if (target == HardwareTargetKey.LENOVO_TB336FU) -46.0f else -48.0f,
                snrDeltaDb = 7.0f,
                minFloorClampEqDb = 20.0f,
                maxFloorClampEqDb = 37.8f,
                silenceThresholdMs = base.silenceThresholdMs,
                calibrationConfidence = 0.50f // Requires >= 0.75f calibration or promotion before Silent Auto-Swap
            )
            AcousticProfileSlot.AUTO_NOISY -> AcousticSlotConfig(
                slot = AcousticProfileSlot.AUTO_NOISY,
                wakeSensitivity = if (target == HardwareTargetKey.LENOVO_TB336FU) 0.76f else 0.78f,
                rmsNoiseGateDb = if (target == HardwareTargetKey.LENOVO_TB336FU) -30.0f else -31.5f,
                snrDeltaDb = 13.5f,
                minFloorClampEqDb = 42.2f,
                maxFloorClampEqDb = 72.0f,
                silenceThresholdMs = 3000L,
                calibrationConfidence = 0.50f // Requires >= 0.75f calibration or promotion before Silent Auto-Swap
            )
            AcousticProfileSlot.DEVELOPER -> AcousticSlotConfig(
                slot = AcousticProfileSlot.DEVELOPER,
                wakeSensitivity = base.wakeSensitivityThreshold,
                rmsNoiseGateDb = base.rmsNoiseGateDb,
                snrDeltaDb = 9.0f,
                minFloorClampEqDb = 20.0f,
                maxFloorClampEqDb = 75.0f,
                silenceThresholdMs = base.silenceThresholdMs,
                calibrationConfidence = 0.80f
            )
        }
    }

    fun defaultVaultFor(target: HardwareTargetKey): DeviceAcousticVault = DeviceAcousticVault(
        hardwareKey = target,
        activeSlot = AcousticProfileSlot.GENERAL,
        silentAutoSwapEnabled = true,
        autoSwitchingArmed = true,
        generalSlot = factoryGeneralSlot(target),
        autoQuietSlot = defaultSlotFor(target, AcousticProfileSlot.AUTO_QUIET),
        autoNoisySlot = defaultSlotFor(target, AcousticProfileSlot.AUTO_NOISY),
        developerSlot = defaultSlotFor(target, AcousticProfileSlot.DEVELOPER)
    )
}

object AcousticVaultJsonCodec {
    private val json = Json { ignoreUnknownKeys = true; isLenient = false }

    fun encodeVault(vault: DeviceAcousticVault): String {
        val clean = vault.sanitize()
        return buildJsonObject {
            put("hardwareKey", JsonPrimitive(clean.hardwareKey.name))
            put("activeSlot", JsonPrimitive(clean.activeSlot.name))
            put("silentAutoSwapEnabled", JsonPrimitive(clean.silentAutoSwapEnabled))
            put("autoSwitchingArmed", JsonPrimitive(clean.autoSwitchingArmed))
            put("autoQuietSlot", encodeSlot(clean.autoQuietSlot))
            put("autoNoisySlot", encodeSlot(clean.autoNoisySlot))
            put("developerSlot", encodeSlot(clean.developerSlot))
        }.toString()
    }

    fun decodeVaultSafely(raw: String?, target: HardwareTargetKey): DeviceAcousticVault {
        if (raw.isNullOrBlank()) return AcousticVaultDefaults.defaultVaultFor(target)
        return try {
            val root = json.parseToJsonElement(raw).jsonObject
            val resolvedTarget = HardwareTargetKey.fromNameOrNull(root["hardwareKey"]?.jsonPrimitive?.content) ?: target
            DeviceAcousticVault(
                hardwareKey = resolvedTarget,
                activeSlot = AcousticProfileSlot.fromName(root["activeSlot"]?.jsonPrimitive?.content),
                silentAutoSwapEnabled = root["silentAutoSwapEnabled"]?.jsonPrimitive?.booleanOrNull ?: true,
                autoSwitchingArmed = root["autoSwitchingArmed"]?.jsonPrimitive?.booleanOrNull ?: true,
                generalSlot = AcousticVaultDefaults.factoryGeneralSlot(resolvedTarget),
                autoQuietSlot = decodeSlot(root["autoQuietSlot"]?.jsonObject, resolvedTarget, AcousticProfileSlot.AUTO_QUIET),
                autoNoisySlot = decodeSlot(root["autoNoisySlot"]?.jsonObject, resolvedTarget, AcousticProfileSlot.AUTO_NOISY),
                developerSlot = decodeSlot(root["developerSlot"]?.jsonObject, resolvedTarget, AcousticProfileSlot.DEVELOPER)
            ).sanitize()
        } catch (_: Throwable) {
            AcousticVaultDefaults.defaultVaultFor(target)
        }
    }

    private fun encodeSlot(s: AcousticSlotConfig): JsonObject = buildJsonObject {
        put("wakeSensitivity", JsonPrimitive(s.wakeSensitivity))
        put("rmsNoiseGateDb", JsonPrimitive(s.rmsNoiseGateDb))
        put("snrDeltaDb", JsonPrimitive(s.snrDeltaDb))
        put("minFloorClampEqDb", JsonPrimitive(s.minFloorClampEqDb))
        put("maxFloorClampEqDb", JsonPrimitive(s.maxFloorClampEqDb))
        put("silenceThresholdMs", JsonPrimitive(s.silenceThresholdMs))
        put("calibrationConfidence", JsonPrimitive(s.calibrationConfidence))
        put("sampleDurationMs", JsonPrimitive(s.sampleDurationMs))
        put("baselineVarianceDb", JsonPrimitive(s.baselineVarianceDb))
        put("lastCalibratedEpochMs", JsonPrimitive(s.lastCalibratedEpochMs))
    }

    private fun decodeSlot(obj: JsonObject?, target: HardwareTargetKey, slot: AcousticProfileSlot): AcousticSlotConfig {
        val def = AcousticVaultDefaults.defaultSlotFor(target, slot)
        if (obj == null) return def
        return AcousticSlotConfig(
            slot = slot,
            wakeSensitivity = obj["wakeSensitivity"]?.jsonPrimitive?.floatOrNull ?: def.wakeSensitivity,
            rmsNoiseGateDb = obj["rmsNoiseGateDb"]?.jsonPrimitive?.floatOrNull ?: def.rmsNoiseGateDb,
            snrDeltaDb = obj["snrDeltaDb"]?.jsonPrimitive?.floatOrNull ?: def.snrDeltaDb,
            minFloorClampEqDb = obj["minFloorClampEqDb"]?.jsonPrimitive?.floatOrNull ?: def.minFloorClampEqDb,
            maxFloorClampEqDb = obj["maxFloorClampEqDb"]?.jsonPrimitive?.floatOrNull ?: def.maxFloorClampEqDb,
            silenceThresholdMs = obj["silenceThresholdMs"]?.jsonPrimitive?.longOrNull ?: def.silenceThresholdMs,
            calibrationConfidence = obj["calibrationConfidence"]?.jsonPrimitive?.floatOrNull ?: def.calibrationConfidence,
            sampleDurationMs = obj["sampleDurationMs"]?.jsonPrimitive?.longOrNull ?: 0L,
            baselineVarianceDb = obj["baselineVarianceDb"]?.jsonPrimitive?.floatOrNull ?: 0f,
            lastCalibratedEpochMs = obj["lastCalibratedEpochMs"]?.jsonPrimitive?.longOrNull ?: 0L
        ).sanitizeForSlot(target)
    }

    fun encodeDiagnostics(entries: List<ModeTaggedDiagnosticEntry>, stats: Map<String, PhraseModeUsageStat>): String {
        return buildJsonObject {
            put("entries", buildJsonArray {
                entries.take(120).forEach { e ->
                    add(buildJsonObject {
                        put("id", JsonPrimitive(e.id))
                        put("ts", JsonPrimitive(e.timestampMs))
                        put("slot", JsonPrimitive(e.activeSlot.name))
                        put("type", JsonPrimitive(e.eventType.name))
                        put("phrase", JsonPrimitive(e.phrase))
                        put("conf", JsonPrimitive(e.confidenceScore))
                        put("thr", JsonPrimitive(e.threshold))
                        put("rms", JsonPrimitive(e.rollingRmsEqDb))
                        put("detail", JsonPrimitive(e.detail))
                    })
                }
            })
            put("stats", buildJsonArray {
                stats.values.take(60).forEach { st ->
                    add(buildJsonObject {
                        put("phrase", JsonPrimitive(st.phrase))
                        put("total", JsonPrimitive(st.totalTriggers))
                        put("lastMs", JsonPrimitive(st.lastUsedEpochMs))
                        put("avgConf", JsonPrimitive(st.rollingConfidenceAvg))
                        put("nearMiss", JsonPrimitive(st.nearMissCount80To95))
                        put("bySlot", buildJsonObject {
                            st.triggersBySlot.forEach { (k, v) -> put(k.name, JsonPrimitive(v)) }
                        })
                        put("nmBySlot", buildJsonObject {
                            st.nearMissesBySlot.forEach { (k, v) -> put(k.name, JsonPrimitive(v)) }
                        })
                    })
                }
            })
        }.toString()
    }

    fun decodeDiagnosticsSafely(raw: String?): Pair<List<ModeTaggedDiagnosticEntry>, Map<String, PhraseModeUsageStat>> {
        if (raw.isNullOrBlank()) return emptyList<ModeTaggedDiagnosticEntry>() to emptyMap()
        return try {
            val root = json.parseToJsonElement(raw).jsonObject
            val entries = (root["entries"] as? JsonArray)?.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val typeName = o["type"]?.jsonPrimitive?.content.orEmpty()
                val evType = ModeDiagnosticEventType.entries.firstOrNull { it.name == typeName }
                    ?: return@mapNotNull null
                ModeTaggedDiagnosticEntry(
                    id = o["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                    timestampMs = o["ts"]?.jsonPrimitive?.longOrNull ?: 0L,
                    activeSlot = AcousticProfileSlot.fromName(o["slot"]?.jsonPrimitive?.content),
                    eventType = evType,
                    phrase = o["phrase"]?.jsonPrimitive?.content.orEmpty(),
                    confidenceScore = o["conf"]?.jsonPrimitive?.floatOrNull ?: 0f,
                    threshold = o["thr"]?.jsonPrimitive?.floatOrNull ?: 0f,
                    rollingRmsEqDb = o["rms"]?.jsonPrimitive?.floatOrNull ?: 32f,
                    detail = o["detail"]?.jsonPrimitive?.content.orEmpty()
                )
            }.orEmpty()
            val stats = LinkedHashMap<String, PhraseModeUsageStat>()
            (root["stats"] as? JsonArray)?.forEach { el ->
                val o = el as? JsonObject ?: return@forEach
                val phrase = o["phrase"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (phrase.isEmpty()) return@forEach
                val bySlotObj = o["bySlot"] as? JsonObject
                val nmBySlotObj = o["nmBySlot"] as? JsonObject
                val bySlot = AcousticProfileSlot.entries.mapNotNull { sl ->
                    val count = bySlotObj?.get(sl.name)?.jsonPrimitive?.intOrNull ?: 0
                    if (count > 0) sl to count else null
                }.toMap()
                val nmBySlot = AcousticProfileSlot.entries.mapNotNull { sl ->
                    val count = nmBySlotObj?.get(sl.name)?.jsonPrimitive?.intOrNull ?: 0
                    if (count > 0) sl to count else null
                }.toMap()
                stats[phrase.lowercase(Locale.US)] = PhraseModeUsageStat(
                    phrase = phrase,
                    totalTriggers = o["total"]?.jsonPrimitive?.intOrNull ?: 0,
                    lastUsedEpochMs = o["lastMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                    rollingConfidenceAvg = o["avgConf"]?.jsonPrimitive?.floatOrNull ?: 0f,
                    nearMissCount80To95 = o["nearMiss"]?.jsonPrimitive?.intOrNull ?: 0,
                    triggersBySlot = bySlot,
                    nearMissesBySlot = nmBySlot
                )
            }
            entries to stats
        } catch (_: Throwable) {
            emptyList<ModeTaggedDiagnosticEntry>() to emptyMap()
        }
    }
}
