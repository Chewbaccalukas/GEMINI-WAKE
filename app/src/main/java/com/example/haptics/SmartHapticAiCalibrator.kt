package com.example.haptics

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.compose.runtime.Immutable
import com.example.profile.HardwareTargetKey
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import kotlin.math.roundToInt

private const val TAG = "SmartHapticAiCalib"

@Immutable
data class HapticCalibrationTelemetrySnapshot(
    val hardwareTarget: HardwareTargetKey,
    val manufacturerAndModel: String,
    val motorCapability: DeviceMotorCapabilityProfile,
    val audioRouteTag: String,
    val currentOffsetMs: Int,
    val currentIntensity: Float,
    val capturedReactionDeltasMs: List<Long>,
    val recentMicroStutterDeltasMs: List<Long>,
    val recentSyncSkewMs: List<Double>
)

@Immutable
data class SmartAiCalibrationResult(
    val recommendedOffsetMs: Int,
    val recommendedIntensity: Float,
    val confidenceLabel: String,
    val reasoningSummary: String
)

sealed interface SmartAiCalibrationUiState {
    data object Idle : SmartAiCalibrationUiState
    data object Analyzing : SmartAiCalibrationUiState
    data class Success(val result: SmartAiCalibrationResult) : SmartAiCalibrationUiState
    data class Error(val message: String) : SmartAiCalibrationUiState
}

/**
 * Built-in Automated AI Smart Calibrator for the Adaptive Haptic Calibration Wizard.
 *
 * Uses Firebase AI Logic (`Firebase.ai.generativeModel("gemini-3.8-flash")`) with structured JSON
 * `Schema.obj(...)` output, lazy initialization (`by lazy`), a 45-second coroutine timeout,
 * cooperative `CancellationException` rethrow, and transparent `SmartAiCalibrationUiState.Error`
 * propagation—analyzing hardware actuator class (`SM-N981U` LRA vs `TB336FU` tablet curve),
 * active audio output route (`BUILTIN_SPEAKER` vs `BLUETOOTH_AUDIO` vs `WIRED_HEADSET`),
 * captured user tap deltas, and live `HapticManager` micro-stutter telemetry.
 */
object SmartHapticAiCalibrator {

    private const val MODEL_NAME = "gemini-3.8-flash"
    private const val INFERENCE_TIMEOUT_MS = 45_000L

    private val calibrationResponseSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "recommendedOffsetMs" to Schema.integer(
                    description = "Optimal haptic sync offset in milliseconds between -100 and 250"
                ),
                "recommendedIntensityPercent" to Schema.integer(
                    description = "Recommended motor intensity percentage between 20 and 100"
                ),
                "confidenceLabel" to Schema.enumeration(
                    values = listOf("HIGH", "MEDIUM", "CALIBRATED"),
                    description = "Confidence level of the AI calibration analysis"
                ),
                "reasoningSummary" to Schema.string(
                    description = "Concise 1-2 sentence diagnostic explanation tailored to this device and audio route"
                )
            )
        )
    }

    private val generativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = calibrationResponseSchema
            }
        )
    }

    @Volatile
    private var inferenceOverrideForTest: (suspend (HapticCalibrationTelemetrySnapshot) -> SmartAiCalibrationResult)? = null

    fun configureForTest(
        override: (suspend (HapticCalibrationTelemetrySnapshot) -> SmartAiCalibrationResult)? = null
    ) {
        inferenceOverrideForTest = override
    }

    fun resetForTest() {
        inferenceOverrideForTest = null
    }

    fun detectActiveAudioRouteTag(context: Context): String {
        return runCatching {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return@runCatching "BUILTIN_SPEAKER"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                when {
                    outputs.any {
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
                    } -> "BLUETOOTH_AUDIO"
                    outputs.any {
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                            it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                            it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                    } -> "WIRED_HEADSET"
                    else -> "BUILTIN_SPEAKER"
                }
            } else {
                @Suppress("DEPRECATION")
                if (audioManager.isBluetoothA2dpOn || audioManager.isBluetoothScoOn) {
                    "BLUETOOTH_AUDIO"
                } else {
                    "BUILTIN_SPEAKER"
                }
            }
        }.getOrDefault("BUILTIN_SPEAKER")
    }

    fun buildTelemetrySnapshot(
        context: Context,
        hardwareTargetOverride: HardwareTargetKey? = null,
        capturedReactionDeltasMs: List<Long> = emptyList()
    ): HapticCalibrationTelemetrySnapshot {
        val swDp = context.resources?.configuration?.smallestScreenWidthDp ?: 412
        val hwTarget = hardwareTargetOverride ?: HardwareTargetKey.detectFromBuild(
            smallestScreenWidthDp = swDp
        )
        val motorCap = HapticManager.resolveDeviceMotorProfile(context)
        val config = HapticLightPreferenceRepository.configState.value
        val timeline = HapticManager.recentStateTimeline.value.take(12)
        return HapticCalibrationTelemetrySnapshot(
            hardwareTarget = hwTarget,
            manufacturerAndModel = "${Build.MANUFACTURER.orEmpty()} ${Build.MODEL.orEmpty()}".trim()
                .ifBlank { hwTarget.displayName },
            motorCapability = motorCap,
            audioRouteTag = detectActiveAudioRouteTag(context),
            currentOffsetMs = config.resolveEffectiveWakeOffsetMs(hwTarget.name),
            currentIntensity = config.effectiveVibrationIntensity,
            capturedReactionDeltasMs = capturedReactionDeltasMs.take(8),
            recentMicroStutterDeltasMs = timeline.map { it.actualMicroStutterDeltaMs },
            recentSyncSkewMs = timeline.map { (it.sensorSyncSkewMs * 10.0).roundToInt() / 10.0 }
        )
    }

    suspend fun runSmartCalibration(
        snapshot: HapticCalibrationTelemetrySnapshot
    ): SmartAiCalibrationUiState {
        return try {
            val testHook = inferenceOverrideForTest
            if (testHook != null) {
                val mocked = withTimeout(INFERENCE_TIMEOUT_MS) { testHook(snapshot) }
                val clamped = mocked.copy(
                    recommendedOffsetMs = mocked.recommendedOffsetMs.coerceIn(
                        HapticLightConfig.MIN_AUDIO_SYNC_OFFSET_MS,
                        HapticLightConfig.MAX_AUDIO_SYNC_OFFSET_MS
                    ),
                    recommendedIntensity = mocked.recommendedIntensity.coerceIn(
                        HapticLightConfig.MIN_SLIDER_VALUE,
                        HapticLightConfig.MAX_SLIDER_VALUE
                    )
                )
                return SmartAiCalibrationUiState.Success(clamped)
            }

            val prompt = buildCalibrationPrompt(snapshot)
            val response = withTimeout(INFERENCE_TIMEOUT_MS) {
                generativeModel.generateContent(prompt)
            }
            val rawJson = response.text ?: throw IllegalStateException("AI calibration returned an empty response.")
            val parsed = parseStructuredCalibrationJson(rawJson)
            SmartAiCalibrationUiState.Success(parsed)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Smart AI haptic calibration timed out after ${INFERENCE_TIMEOUT_MS}ms", e)
            SmartAiCalibrationUiState.Error("Smart AI calibration timed out after 45 seconds. Please try again or enter milliseconds manually.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Smart AI haptic calibration failed", e)
            SmartAiCalibrationUiState.Error(
                e.localizedMessage ?: "Smart AI calibration failed. Check network/App Check status or enter latency manually."
            )
        }
    }

    internal fun parseStructuredCalibrationJson(jsonString: String): SmartAiCalibrationResult {
        val json = JSONObject(jsonString)
        val rawOffset = json.getInt("recommendedOffsetMs")
        val rawIntensityPct = json.optInt("recommendedIntensityPercent", 80)
        val conf = json.optString("confidenceLabel", "CALIBRATED")
        val summary = json.optString(
            "reasoningSummary",
            "Calibrated audio-haptic wake offset using hardware actuator and route latency profile."
        )
        return SmartAiCalibrationResult(
            recommendedOffsetMs = rawOffset.coerceIn(
                HapticLightConfig.MIN_AUDIO_SYNC_OFFSET_MS,
                HapticLightConfig.MAX_AUDIO_SYNC_OFFSET_MS
            ),
            recommendedIntensity = (rawIntensityPct / 100f).coerceIn(
                HapticLightConfig.MIN_SLIDER_VALUE,
                HapticLightConfig.MAX_SLIDER_VALUE
            ),
            confidenceLabel = conf,
            reasoningSummary = summary
        )
    }

    private fun buildCalibrationPrompt(snapshot: HapticCalibrationTelemetrySnapshot): String {
        return """
            You are an Android audio-haptic hardware synchronization engineer calibrating wake-word notifications.
            Compute the optimal Haptic Offset Profile in milliseconds (-100 to +250) so tactile confirmation aligns perceptually with wake-word audio start.
            Positive offset delays haptic initiation after audio trigger (useful for Bluetooth A2DP/BLE audio buffer latency or ultra-fast LRA rise time); negative offset pre-fires slow ERM motors ahead of audio.
            
            Device Target: ${snapshot.hardwareTarget.name} (${snapshot.hardwareTarget.displayName})
            Build Model: ${snapshot.manufacturerAndModel}
            Motor Actuator Profile: ${snapshot.motorCapability.id} (${snapshot.motorCapability.displayLabel})
            Active Audio Output Route: ${snapshot.audioRouteTag}
            Current Offset: ${snapshot.currentOffsetMs} ms
            Current Intensity: ${(snapshot.currentIntensity * 100f).roundToInt()}%
            User Tap-Helper Reaction Deltas (ms, subtract ~185ms human tactile reaction time when non-empty): ${snapshot.capturedReactionDeltasMs}
            Recent HAL Micro-Stutter Jitter Deltas (ms): ${snapshot.recentMicroStutterDeltasMs}
            Recent Raw Sensor Sync Skew (ms): ${snapshot.recentSyncSkewMs}
        """.trimIndent()
    }
}
