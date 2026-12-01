package com.example.voice

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.compose.runtime.Immutable
import com.example.haptics.SmartHapticAiCalibrator
import com.example.profile.AcousticProfileSlot
import com.example.profile.AcousticProfileVaultManager
import com.example.profile.HardwareProfileOptimizerAndSyncManager
import com.example.profile.HardwareTargetKey
import com.example.util.NetworkStatusTracker
import com.example.util.VoiceDiagnosticLogManager
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import kotlin.math.roundToInt

private const val TAG = "WakeSensitivityAiTuner"

enum class SensitivityControlMode(val displayLabel: String) {
    MANUAL("Manual Threshold"),
    AI_AUTO_BIAS("AI Auto + Bias Offset"),
    DEVELOPER_OVERRIDE("Developer Manual Override")
}

enum class AiTuningStatus(val badgeLabel: String) {
    IDLE("Ready"),
    TUNING("Analyzing Acoustics & Logs…"),
    AI_APPLIED("AI Tuned"),
    OFFLINE_HELD("Offline • Holding Last Calibrated"),
    ERROR_HELD("AI Unavailable • Holding Last Calibrated")
}

@Immutable
data class WakeSensitivityConfig(
    val aiAutoEnabled: Boolean = false,
    val manualThreshold: Float = WakeSensitivityAiTuner.DEFAULT_SENSITIVITY,
    val aiTargetThreshold: Float = WakeSensitivityAiTuner.DEFAULT_SENSITIVITY,
    val aiBiasOffset: Float = 0.0f,
    val lastWorkingCalibratedThreshold: Float = WakeSensitivityAiTuner.DEFAULT_SENSITIVITY,
    val tuningStatus: AiTuningStatus = AiTuningStatus.IDLE,
    val lastReasoningSummary: String = "",
    val lastCalibratedEpochMs: Long = 0L,
    val lastFailureMessage: String? = null
) {
    fun resolveControlMode(isDeveloperSlotActive: Boolean): SensitivityControlMode = when {
        isDeveloperSlotActive -> SensitivityControlMode.DEVELOPER_OVERRIDE
        aiAutoEnabled -> SensitivityControlMode.AI_AUTO_BIAS
        else -> SensitivityControlMode.MANUAL
    }

    /**
     * Resolves the effective STT/VAD sensitivity threshold (`0.50f..0.98f`).
     *
     * - When Developer slot is active or AI Auto-Adjust is OFF, returns [manualThreshold].
     * - When AI Auto-Adjust is ON, anchors on [lastWorkingCalibratedThreshold] (which equals
     *   [aiTargetThreshold] after successful calibration and automatically holds the last working
     *   calibrated value when offline or if Gemini errors out) plus [aiBiasOffset] (`-0.15f..+0.15f`).
     */
    fun resolveEffectiveThreshold(isDeveloperSlotActive: Boolean = false): Float {
        if (isDeveloperSlotActive || !aiAutoEnabled) {
            return manualThreshold.coerceIn(
                WakeSensitivityAiTuner.MIN_SENSITIVITY,
                WakeSensitivityAiTuner.MAX_SENSITIVITY
            )
        }
        val base = lastWorkingCalibratedThreshold.coerceIn(
            WakeSensitivityAiTuner.MIN_SENSITIVITY,
            WakeSensitivityAiTuner.MAX_SENSITIVITY
        )
        val bias = aiBiasOffset.coerceIn(
            WakeSensitivityAiTuner.MIN_BIAS_OFFSET,
            WakeSensitivityAiTuner.MAX_BIAS_OFFSET
        )
        return (base + bias).coerceIn(
            WakeSensitivityAiTuner.MIN_SENSITIVITY,
            WakeSensitivityAiTuner.MAX_SENSITIVITY
        )
    }

    fun sanitized(): WakeSensitivityConfig = copy(
        manualThreshold = manualThreshold.coerceIn(
            WakeSensitivityAiTuner.MIN_SENSITIVITY,
            WakeSensitivityAiTuner.MAX_SENSITIVITY
        ),
        aiTargetThreshold = aiTargetThreshold.coerceIn(
            WakeSensitivityAiTuner.MIN_SENSITIVITY,
            WakeSensitivityAiTuner.MAX_SENSITIVITY
        ),
        aiBiasOffset = aiBiasOffset.coerceIn(
            WakeSensitivityAiTuner.MIN_BIAS_OFFSET,
            WakeSensitivityAiTuner.MAX_BIAS_OFFSET
        ),
        lastWorkingCalibratedThreshold = lastWorkingCalibratedThreshold.coerceIn(
            WakeSensitivityAiTuner.MIN_SENSITIVITY,
            WakeSensitivityAiTuner.MAX_SENSITIVITY
        )
    )
}

@Immutable
data class WakeSensitivityTelemetryDigest(
    val hardwareTarget: HardwareTargetKey,
    val manufacturerAndModel: String,
    val activeAcousticSlot: AcousticProfileSlot,
    val rollingAmbientP20EqDb: Float,
    val currentThreshold: Float,
    val lastWorkingCalibratedThreshold: Float,
    val nearMissCount: Int,
    val rejectedCount: Int,
    val matchedCount: Int,
    val belowVadCount: Int,
    val recentRecognitionErrorCount: Int,
    val activeAudioRoute: String,
    val isNetworkAvailable: Boolean
)

@Immutable
data class AiSensitivityRecommendation(
    val recommendedThreshold: Float,
    val balanceProfile: String,
    val reasoningSummary: String
)

sealed interface AiTuningOutcome {
    data class Success(
        val recommendedThreshold: Float,
        val ruleBaselineThreshold: Float,
        val balanceProfile: String,
        val reasoningSummary: String
    ) : AiTuningOutcome

    data class HeldLastKnownGood(
        val heldThreshold: Float,
        val status: AiTuningStatus,
        val reasonMessage: String
    ) : AiTuningOutcome
}

/**
 * Hybrid On-Device Acoustic Rules + Firebase AI Logic (`gemini-3.8-flash`) Sensitivity Auto-Tuner.
 *
 * Strictly read-only over existing single-engine `SpeechRecognitionCoordinator` / `AcousticProfileVaultManager`
 * telemetry and diagnostic logs: never opens an `AudioRecord` loop or re-introduces a standalone wake-word
 * detector. Holds [WakeSensitivityConfig.lastWorkingCalibratedThreshold] whenever offline or if Gemini
 * inference fails or times out.
 */
object WakeSensitivityAiTuner {

    const val MIN_SENSITIVITY = 0.50f
    const val MAX_SENSITIVITY = 0.98f
    const val DEFAULT_SENSITIVITY = 0.78f
    const val MIN_BIAS_OFFSET = -0.15f
    const val MAX_BIAS_OFFSET = 0.15f
    const val MAX_GEMINI_DELTA_FROM_RULES = 0.12f

    private const val MODEL_NAME = "gemini-3.8-flash"
    private const val INFERENCE_TIMEOUT_MS = 45_000L

    private val responseSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "recommendedThresholdPercent" to Schema.integer(
                    description = "Recommended STT/VAD sensitivity threshold percentage between 50 and 98"
                ),
                "balanceProfile" to Schema.enumeration(
                    values = listOf("RESPONSIVE", "BALANCED", "STRICT_GUARD"),
                    description = "Resulting balance between speech responsiveness and false-trigger rejection"
                ),
                "reasoningSummary" to Schema.string(
                    description = "Concise 1-2 sentence explanation referencing room noise floor and trigger logs"
                )
            )
        )
    }

    private val generativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = responseSchema
            }
        )
    }

    @Volatile
    private var inferenceOverrideForTest: (suspend (WakeSensitivityTelemetryDigest) -> AiSensitivityRecommendation)? = null

    @Volatile
    private var networkAvailabilityOverrideForTest: Boolean? = null

    fun configureForTest(
        inferenceOverride: (suspend (WakeSensitivityTelemetryDigest) -> AiSensitivityRecommendation)? = null,
        networkAvailableOverride: Boolean? = null
    ) {
        inferenceOverrideForTest = inferenceOverride
        networkAvailabilityOverrideForTest = networkAvailableOverride
    }

    fun resetForTest() {
        inferenceOverrideForTest = null
        networkAvailabilityOverrideForTest = null
    }

    /**
     * Deterministic on-device acoustic + log-driven rule baseline (`0.50f..0.98f`).
     */
    fun computeOnDeviceRuleRecommendation(
        digest: WakeSensitivityTelemetryDigest
    ): AiSensitivityRecommendation {
        var score = when {
            digest.rollingAmbientP20EqDb >= 54f -> 0.88f
            digest.rollingAmbientP20EqDb >= 42f -> 0.83f
            digest.rollingAmbientP20EqDb <= 32f -> 0.71f
            else -> DEFAULT_SENSITIVITY
        }

        // Hardware acoustic posture tuning: IdeaTab desk far-field vs Note 20 5G handheld
        score += when (digest.hardwareTarget) {
            HardwareTargetKey.LENOVO_TB336FU -> -0.02f
            HardwareTargetKey.SAMSUNG_SM_N981U -> if (digest.rollingAmbientP20EqDb >= 42f) 0.02f else 0.0f
            HardwareTargetKey.GENERAL_ANDROID -> 0.0f
        }

        // Balance responsiveness (near-misses & below-VAD drops) vs false triggers (rejected / noise spikes)
        val missedTotal = digest.nearMissCount + digest.belowVadCount
        val totalLogs = (missedTotal + digest.matchedCount + digest.rejectedCount).coerceAtLeast(1)
        val missRatio = missedTotal.toFloat() / totalLogs.toFloat()
        val rejectRatio = digest.rejectedCount.toFloat() / totalLogs.toFloat()

        if (missedTotal >= 2 && missRatio > rejectRatio) {
            score -= (0.04f + (missRatio * 0.06f)).coerceAtMost(0.10f)
        } else if (digest.rejectedCount >= 3 && rejectRatio >= 0.35f) {
            score += (0.03f + (rejectRatio * 0.05f)).coerceAtMost(0.09f)
        }

        val clamped = ((score.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY) * 100f).roundToInt() / 100f)
            .coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY)
        val profile = when {
            clamped <= 0.70f -> "RESPONSIVE"
            clamped >= 0.84f -> "STRICT_GUARD"
            else -> "BALANCED"
        }
        val summary = "On-device rules (${digest.rollingAmbientP20EqDb.roundToInt()} dB eq floor, " +
            "${digest.nearMissCount} near-misses, ${digest.rejectedCount} rejected) suggest ${(clamped * 100f).roundToInt()}% ($profile)."
        return AiSensitivityRecommendation(
            recommendedThreshold = clamped,
            balanceProfile = profile,
            reasoningSummary = summary
        )
    }

    /**
     * Collects a read-only telemetry snapshot across acoustic vault, STT/VAD near-miss logs,
     * diagnostic logs, hardware profile, and connectivity without touching `AudioRecord`.
     */
    fun buildTelemetryDigest(
        context: Context,
        currentConfig: WakeSensitivityConfig
    ): WakeSensitivityTelemetryDigest {
        val appCtx = context.applicationContext ?: context
        val swDp = appCtx.resources?.configuration?.smallestScreenWidthDp ?: 412
        val hwTarget = HardwareProfileOptimizerAndSyncManager.activeEnvelope.value.hardwareKey
            .takeIf { it != HardwareTargetKey.GENERAL_ANDROID }
            ?: HardwareTargetKey.detectFromBuild(smallestScreenWidthDp = swDp)
        val vaultTelemetry = AcousticProfileVaultManager.liveTelemetry.value
        val evalEntries = WakeNearMissDiagnosticsRegistry.entriesFlow.value.take(40)
        val nearMissCount = evalEntries.count { it.outcome == WakeEvaluationOutcome.NEAR_MISS }
        val rejectedCount = evalEntries.count { it.outcome == WakeEvaluationOutcome.REJECTED }
        val matchedCount = evalEntries.count { it.outcome == WakeEvaluationOutcome.MATCHED }
        val belowVadCount = evalEntries.count { it.outcome == WakeEvaluationOutcome.BELOW_VAD_RMS }
        val recentErrors = VoiceDiagnosticLogManager.getBusyCount() + VoiceDiagnosticLogManager.getNoMatchCount()
        val networkOk = networkAvailabilityOverrideForTest
            ?: runCatching { NetworkStatusTracker.resolveCurrentState(appCtx).isConnected }.getOrDefault(false)

        return WakeSensitivityTelemetryDigest(
            hardwareTarget = hwTarget,
            manufacturerAndModel = "${Build.MANUFACTURER.orEmpty()} ${Build.MODEL.orEmpty()}".trim()
                .ifBlank { hwTarget.displayName },
            activeAcousticSlot = vaultTelemetry.activeSlot,
            rollingAmbientP20EqDb = vaultTelemetry.rollingP20AmbientEqDb,
            currentThreshold = currentConfig.resolveEffectiveThreshold(
                isDeveloperSlotActive = vaultTelemetry.activeSlot == AcousticProfileSlot.DEVELOPER
            ),
            lastWorkingCalibratedThreshold = currentConfig.lastWorkingCalibratedThreshold,
            nearMissCount = nearMissCount,
            rejectedCount = rejectedCount,
            matchedCount = matchedCount,
            belowVadCount = belowVadCount,
            recentRecognitionErrorCount = recentErrors,
            activeAudioRoute = SmartHapticAiCalibrator.detectActiveAudioRouteTag(appCtx),
            isNetworkAvailable = networkOk
        )
    }

    /**
     * Runs combined On-Device Rules + Gemini (`gemini-3.8-flash`) analysis.
     *
     * When offline or if Gemini inference fails/times out, returns [AiTuningOutcome.HeldLastKnownGood]
     * preserving [WakeSensitivityTelemetryDigest.lastWorkingCalibratedThreshold].
     */
    suspend fun tuneSensitivity(
        digest: WakeSensitivityTelemetryDigest
    ): AiTuningOutcome {
        val heldBaseline = digest.lastWorkingCalibratedThreshold.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY)
        if (!digest.isNetworkAvailable && inferenceOverrideForTest == null) {
            return AiTuningOutcome.HeldLastKnownGood(
                heldThreshold = heldBaseline,
                status = AiTuningStatus.OFFLINE_HELD,
                reasonMessage = "Offline — holding last working calibrated threshold (${(heldBaseline * 100f).roundToInt()}%)."
            )
        }

        val ruleBaseline = computeOnDeviceRuleRecommendation(digest)
        return try {
            val testHook = inferenceOverrideForTest
            val aiRecommendation = if (testHook != null) {
                withTimeout(INFERENCE_TIMEOUT_MS) { testHook(digest) }
            } else {
                val prompt = buildCalibrationPrompt(digest, ruleBaseline)
                val response = withTimeout(INFERENCE_TIMEOUT_MS) {
                    generativeModel.generateContent(prompt)
                }
                val rawJson = response.text
                    ?: throw IllegalStateException("Gemini sensitivity tuner returned an empty response.")
                parseStructuredJson(rawJson)
            }

            val minBounded = (ruleBaseline.recommendedThreshold - MAX_GEMINI_DELTA_FROM_RULES)
                .coerceAtLeast(MIN_SENSITIVITY)
            val maxBounded = (ruleBaseline.recommendedThreshold + MAX_GEMINI_DELTA_FROM_RULES)
                .coerceAtMost(MAX_SENSITIVITY)
            val finalThreshold = ((aiRecommendation.recommendedThreshold
                .coerceIn(minBounded, maxBounded) * 100f).roundToInt() / 100f)
                .coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY)

            AiTuningOutcome.Success(
                recommendedThreshold = finalThreshold,
                ruleBaselineThreshold = ruleBaseline.recommendedThreshold,
                balanceProfile = aiRecommendation.balanceProfile,
                reasoningSummary = aiRecommendation.reasoningSummary.ifBlank { ruleBaseline.reasoningSummary }
            )
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini sensitivity tuning timed out after ${INFERENCE_TIMEOUT_MS}ms", e)
            AiTuningOutcome.HeldLastKnownGood(
                heldThreshold = heldBaseline,
                status = AiTuningStatus.ERROR_HELD,
                reasonMessage = "AI tuning timed out — holding last working calibrated threshold (${(heldBaseline * 100f).roundToInt()}%)."
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini sensitivity tuning failed; holding last calibrated threshold", e)
            AiTuningOutcome.HeldLastKnownGood(
                heldThreshold = heldBaseline,
                status = AiTuningStatus.ERROR_HELD,
                reasonMessage = "AI unavailable (${e.localizedMessage ?: "error"}) — holding last calibrated threshold (${(heldBaseline * 100f).roundToInt()}%)."
            )
        }
    }

    internal fun parseStructuredJson(jsonString: String): AiSensitivityRecommendation {
        val json = JSONObject(jsonString)
        val pct = json.getInt("recommendedThresholdPercent").coerceIn(50, 98)
        val profile = json.optString("balanceProfile", "BALANCED")
        val summary = json.optString(
            "reasoningSummary",
            "Balanced STT speech-onset confidence and ambient noise-floor gate."
        )
        return AiSensitivityRecommendation(
            recommendedThreshold = (pct / 100f).coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY),
            balanceProfile = profile,
            reasoningSummary = summary
        )
    }

    private fun buildCalibrationPrompt(
        digest: WakeSensitivityTelemetryDigest,
        ruleBaseline: AiSensitivityRecommendation
    ): String {
        return """
            You are calibrating an Android single-engine SpeechRecognizer VAD and STT speech-onset confidence threshold (50%..98%).
            Lower percentages (50%..70%) increase responsiveness for soft/far-field speech; higher percentages (82%..98%) prevent false triggers from background noise, fans, or low-confidence chatter.
            
            Device Target: ${digest.hardwareTarget.name} (${digest.hardwareTarget.displayName})
            Build Model: ${digest.manufacturerAndModel}
            Active Acoustic Slot: ${digest.activeAcousticSlot.name}
            Audio Output Route: ${digest.activeAudioRoute}
            Rolling P20 Ambient Noise Floor: ${"%.1f".format(digest.rollingAmbientP20EqDb)} dB eq
            Current Effective Threshold: ${(digest.currentThreshold * 100f).roundToInt()}%
            On-Device Acoustic Rule Baseline: ${(ruleBaseline.recommendedThreshold * 100f).roundToInt()}% (${ruleBaseline.balanceProfile})
            Recent Trigger Telemetry -> Matched: ${digest.matchedCount}, Near-Misses (soft/missed): ${digest.nearMissCount}, Below-VAD Drops: ${digest.belowVadCount}, Rejected/Spurious: ${digest.rejectedCount}, SR Errors: ${digest.recentRecognitionErrorCount}
            
            Recommend the optimal threshold percentage (50..98) balancing responsiveness and false-trigger protection, plus a concise 1-2 sentence reasoningSummary.
        """.trimIndent()
    }
}
