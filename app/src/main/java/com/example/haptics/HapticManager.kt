package com.example.haptics

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.runtime.Immutable
import com.example.util.AppSettingsManager
import com.example.util.NotificationDeliveryMode
import com.example.voice.AudioStateMediator
import com.example.voice.VoiceActivityState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.math.roundToInt

@Immutable
data class HapticStateTimelineSample(
    val id: Long,
    val timestampMs: Long,
    val audioTriggerAtMs: Long,
    val hapticInitiatedAtMs: Long,
    val durationMs: Long,
    val scheduledSyncOffsetMs: Int,
    val actualMicroStutterDeltaMs: Long,
    val stateMachinePhase: String,
    val eventType: String,
    val confidenceScore: Float,
    val confidenceTier: WakeConfidenceHapticTier?,
    val peakAmplitude: Int,
    val hardwareDelivered: Boolean,
    val droppedSignalReason: String? = null,
    val audioSensorElapsedNanos: Long = 0L,
    val hapticSensorElapsedNanos: Long = 0L,
    val sensorSyncSkewMs: Double = 0.0
)

@Immutable
data class RecordedTapRhythmSequence(
    val tapIntervalsMs: List<Long>,
    val timingsMs: List<Long>,
    val amplitudes: List<Int>
)

@Immutable
data class TriggerWaveformStutterRecord(
    val id: Long,
    val triggerLabel: String,
    val audioTriggerTimestampMs: Long,
    val hapticInitiatedTimestampMs: Long,
    val hapticDurationMs: Long,
    val confidenceScore: Float,
    val waveformEnvelope: List<Float>,
    val stateMachinePhase: String,
    val syncOffsetAppliedMs: Int,
    val microStutterDetected: Boolean,
    val signalDropped: Boolean
)

/**
 * Hardware-aware Haptic Manager utility defining:
 * 1. Confidence-level wake vibration signatures (`PARTIAL_MATCH` vs `CONFIRMED_TRIGGER`).
 * 2. Dedicated DataStore-gated `Wake Word Detected` vs `System Error` feedback channels.
 * 3. Device-specific motor capability scaling across Samsung Galaxy Note 20 5G (`SM-N981U` LRA)
 *    and Lenovo IdeaTab Gen 2 (tablet ERM / vibrator-less visual fallback).
 * 4. Custom recorded rhythm-pad waveform builder & previewer.
 * 5. Live vibration magnitude flow ([liveHapticMagnitude]) synchronized with listening ripple & border glow.
 * 6. Real-time diagnostic state-machine duration & waveform micro-stutter telemetry.
 */
object HapticManager {

    private const val MAX_TIMELINE_SAMPLES = 48
    private const val MAX_WAVEFORM_RECORDS = 24
    private const val PARTIAL_MATCH_COOLDOWN_MS = 650L
    private const val MICRO_STUTTER_THRESHOLD_MS = 45L

    val PARTIAL_MATCH_TIMINGS_MS = longArrayOf(0L, 16L)
    val PARTIAL_MATCH_AMPLITUDES = intArrayOf(0, 95)

    val CONFIRMED_DEFAULT_TIMINGS_MS = longArrayOf(0L, 34L, 42L, 68L)
    val CONFIRMED_DEFAULT_AMPLITUDES = intArrayOf(0, 185, 0, 250)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var magnitudeDecayJob: Job? = null
    private var sampleSeq: Long = 0L

    @Volatile
    private var lastPartialTickMs: Long = 0L

    @Volatile
    private var clockMsProvider: () -> Long = { System.currentTimeMillis() }

    @Volatile
    private var clockNanosProvider: () -> Long = {
        val elapsed = runCatching { android.os.SystemClock.elapsedRealtimeNanos() }.getOrDefault(0L)
        if (elapsed > 0L) elapsed else System.nanoTime()
    }

    @Volatile
    private var motorOverrideForTest: DeviceMotorCapabilityProfile? = null

    @Volatile
    private var vibrateHookForTest: ((LongArray, IntArray, Boolean) -> Boolean)? = null

    private val timelineDeque = ConcurrentLinkedDeque<HapticStateTimelineSample>()
    private val waveformDeque = ConcurrentLinkedDeque<TriggerWaveformStutterRecord>()
    private val rollingRmsEnvelope = ConcurrentLinkedDeque<Float>()

    private val _liveHapticMagnitude = MutableStateFlow(0f)
    val liveHapticMagnitude: StateFlow<Float> = _liveHapticMagnitude.asStateFlow()

    private val _recentStateTimeline = MutableStateFlow<List<HapticStateTimelineSample>>(emptyList())
    val recentStateTimeline: StateFlow<List<HapticStateTimelineSample>> = _recentStateTimeline.asStateFlow()

    private val _recentTriggerWaveforms = MutableStateFlow<List<TriggerWaveformStutterRecord>>(emptyList())
    val recentTriggerWaveforms: StateFlow<List<TriggerWaveformStutterRecord>> = _recentTriggerWaveforms.asStateFlow()

    fun currentSensorElapsedNanos(): Long = clockNanosProvider()

    fun configureForTest(
        clockMs: () -> Long = { System.currentTimeMillis() },
        motorProfileOverride: DeviceMotorCapabilityProfile? = null,
        onVibrate: ((LongArray, IntArray, Boolean) -> Boolean)? = null,
        clockNanos: (() -> Long)? = null
    ) {
        clockMsProvider = clockMs
        clockNanosProvider = clockNanos ?: { clockMs() * 1_000_000L }
        motorOverrideForTest = motorProfileOverride
        vibrateHookForTest = onVibrate
    }

    fun resetForTest() {
        magnitudeDecayJob?.cancel()
        magnitudeDecayJob = null
        sampleSeq = 0L
        lastPartialTickMs = 0L
        timelineDeque.clear()
        waveformDeque.clear()
        rollingRmsEnvelope.clear()
        _liveHapticMagnitude.value = 0f
        _recentStateTimeline.value = emptyList()
        _recentTriggerWaveforms.value = emptyList()
        clockMsProvider = { System.currentTimeMillis() }
        clockNanosProvider = {
            val elapsed = runCatching { android.os.SystemClock.elapsedRealtimeNanos() }.getOrDefault(0L)
            if (elapsed > 0L) elapsed else System.nanoTime()
        }
        motorOverrideForTest = null
        vibrateHookForTest = null
    }

    fun clearDiagnostics() {
        timelineDeque.clear()
        waveformDeque.clear()
        _recentStateTimeline.value = emptyList()
        _recentTriggerWaveforms.value = emptyList()
    }

    /**
     * Feeds normalized audio RMS samples (`0f..1f`) from the passive/active voice stream so
     * wake triggers capture a 24-bin waveform window overlaid with haptic initiation timestamps.
     */
    fun recordAudioWaveformSample(normalizedRms: Float) {
        val clamped = normalizedRms.coerceIn(0f, 1f)
        rollingRmsEnvelope.addLast(clamped)
        while (rollingRmsEnvelope.size > 24) {
            rollingRmsEnvelope.pollFirst()
        }
    }

    /**
     * Detects hardware vibration motor capabilities to keep perceived tactile strength consistent
     * between Samsung Galaxy Note 20 5G (`SM-N981U` LRA) and Lenovo IdeaTab Gen 2.
     */
    fun resolveDeviceMotorProfile(
        context: Context?,
        modelOverride: String = Build.MODEL.orEmpty(),
        manufacturerOverride: String = Build.MANUFACTURER.orEmpty()
    ): DeviceMotorCapabilityProfile {
        motorOverrideForTest?.let { return it }
        val vibrator = resolveVibrator(context)
        val hasMotor = runCatching { vibrator?.hasVibrator() == true }.getOrDefault(false)
        if (!hasMotor) {
            return DeviceMotorCapabilityProfile.VISUAL_FALLBACK_NO_MOTOR
        }
        val hasAmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { vibrator?.hasAmplitudeControl() == true }.getOrDefault(false)
        } else {
            false
        }
        val upperModel = modelOverride.uppercase(Locale.US)
        val upperMfg = manufacturerOverride.uppercase(Locale.US)
        val isSamsungNoteOrFlagshipLra = hasAmp && (
            upperModel.contains("SM-N981") ||
                upperModel.contains("SM-N986") ||
                upperMfg.contains("SAMSUNG")
            )
        return if (isSamsungNoteOrFlagshipLra) {
            DeviceMotorCapabilityProfile.SAMSUNG_LRA_PRECISION
        } else {
            DeviceMotorCapabilityProfile.TABLET_OR_ERM_BOOSTED
        }
    }

    /**
     * Scales timings and amplitudes using user intensity, selected [HapticProfilePreset], and
     * hardware [DeviceMotorCapabilityProfile].
     */
    fun scaleWaveformForDeviceAndProfile(
        context: Context?,
        baseTimingsMs: LongArray,
        baseAmplitudes: IntArray,
        userIntensity: Float = HapticLightPreferenceRepository.configState.value.effectiveVibrationIntensity,
        profile: HapticProfilePreset = HapticLightPreferenceRepository.configState.value.activeProfile
    ): Pair<LongArray, IntArray> {
        val motorProfile = resolveDeviceMotorProfile(context)
        val intensityFactor = userIntensity.coerceIn(0.10f, 1.0f)
        val combinedGain = (intensityFactor * profile.amplitudeMultiplier * motorProfile.gainScale)
            .coerceIn(0f, 1.35f)
        val durationScale = profile.durationMultiplier.coerceIn(0.65f, 1.50f)

        val scaledTimings = LongArray(baseTimingsMs.size) { idx ->
            val raw = baseTimingsMs[idx]
            if (idx == 0 && raw == 0L) 0L else (raw * durationScale).roundToInt().toLong().coerceAtLeast(10L)
        }
        val scaledAmps = IntArray(baseAmplitudes.size) { idx ->
            val raw = baseAmplitudes.getOrElse(idx) { 0 }
            if (raw <= 0 || motorProfile == DeviceMotorCapabilityProfile.VISUAL_FALLBACK_NO_MOTOR) {
                0
            } else {
                (raw * combinedGain).roundToInt().coerceIn(motorProfile.minEffectiveAmplitude, 255)
            }
        }
        return scaledTimings to scaledAmps
    }

    /**
     * Converts press/release durations recorded on the interactive Tap-and-Hold Rhythm Pad into a
     * valid Android [VibrationEffect.createWaveform] `(timingsMs, amplitudes)` pair.
     *
     * Even indices (`0, 2, 4...`) represent off/wait gaps; odd indices (`1, 3, 5...`) represent active buzzes.
     */
    fun buildCustomWaveformFromTapHolds(
        holdDurationsMs: List<Long>,
        gapDurationsMs: List<Long>,
        holdNormalizedIntensities: List<Float> = emptyList()
    ): Pair<List<Long>, List<Int>> {
        if (holdDurationsMs.isEmpty()) {
            return CONFIRMED_DEFAULT_TIMINGS_MS.toList() to CONFIRMED_DEFAULT_AMPLITUDES.toList()
        }
        val timings = ArrayList<Long>(holdDurationsMs.size * 2)
        val amplitudes = ArrayList<Int>(holdDurationsMs.size * 2)
        for (i in holdDurationsMs.indices) {
            val waitMs = if (i == 0) 0L else gapDurationsMs.getOrElse(i - 1) { 45L }.coerceIn(18L, 800L)
            val holdMs = holdDurationsMs[i].coerceIn(18L, 650L)
            val holdNorm = holdNormalizedIntensities.getOrElse(i) {
                (0.55f + (holdMs.toFloat() / 500f) * 0.45f).coerceIn(0.45f, 1.0f)
            }
            val amp = (holdNorm * 255f).roundToInt().coerceIn(55, 255)
            timings.add(waitMs)
            amplitudes.add(0)
            timings.add(holdMs)
            amplitudes.add(amp)
        }
        return timings to amplitudes
    }

    /**
     * Converts button tap timestamps recorded in the **Haptic Rhythm Lab** into exact inter-tap
     * intervals (`gapMs = max(18ms, rawDelta - pulseDurationMs)`) and an Android
     * [VibrationEffect.createWaveform] `(timingsMs, amplitudes)` sequence.
     */
    fun buildWaveformFromTapIntervals(
        tapTimestampsMs: List<Long>,
        pulseDurationMs: Long = 38L,
        pulseAmplitude: Int = 225
    ): RecordedTapRhythmSequence {
        if (tapTimestampsMs.isEmpty()) {
            return RecordedTapRhythmSequence(
                tapIntervalsMs = emptyList(),
                timingsMs = CONFIRMED_DEFAULT_TIMINGS_MS.toList(),
                amplitudes = CONFIRMED_DEFAULT_AMPLITUDES.toList()
            )
        }
        val cleanPulse = pulseDurationMs.coerceIn(18L, 180L)
        val cleanAmp = pulseAmplitude.coerceIn(60, 255)
        if (tapTimestampsMs.size == 1) {
            return RecordedTapRhythmSequence(
                tapIntervalsMs = emptyList(),
                timingsMs = listOf(0L, cleanPulse),
                amplitudes = listOf(0, cleanAmp)
            )
        }
        val sorted = tapTimestampsMs.take(16)
        val rawIntervals = ArrayList<Long>(sorted.size - 1)
        val timings = ArrayList<Long>(sorted.size * 2)
        val amplitudes = ArrayList<Int>(sorted.size * 2)

        for (i in sorted.indices) {
            if (i == 0) {
                timings.add(0L)
            } else {
                val rawDelta = (sorted[i] - sorted[i - 1]).coerceIn(28L, 2400L)
                rawIntervals.add(rawDelta)
                val silenceGap = (rawDelta - cleanPulse).coerceIn(18L, 2200L)
                timings.add(silenceGap)
            }
            amplitudes.add(0)
            // Accent the final beat slightly for crisp tactile closure
            val beatAmp = if (i == sorted.lastIndex) {
                (cleanAmp + 25).coerceAtMost(255)
            } else {
                cleanAmp
            }
            timings.add(cleanPulse)
            amplitudes.add(beatAmp)
        }
        return RecordedTapRhythmSequence(
            tapIntervalsMs = rawIntervals,
            timingsMs = timings,
            amplitudes = amplitudes
        )
    }

    /**
     * Triggers confidence-aware haptic feedback for wake-word detection:
     * - `PARTIAL_MATCH`: subtle crisp pre-tick when confidence approaches threshold (`>= threshold - 0.14f`).
     * - `CONFIRMED_TRIGGER`: full custom rhythm pattern (if enabled) or active [HapticProfilePreset] signature.
     */
    fun triggerWakeWordConfidenceHaptic(
        context: Context,
        matchedPhrase: String,
        confidenceScore: Float,
        threshold: Float,
        audioTriggerTimestampMs: Long = clockMsProvider(),
        appliedSyncOffsetMs: Int = HapticLightPreferenceRepository.configState.value.hapticAudioSyncOffsetMs,
        audioSensorElapsedNanos: Long = 0L
    ): Boolean {
        HapticFeedbackManager.initContext(context)
        val config = HapticLightPreferenceRepository.configState.value
        val wakeEnabled = config.wakeWordDetectedHapticEnabled &&
            AppSettingsManager.isWakeWordDetectedHapticEnabled(context)
        val tier = if (confidenceScore >= threshold) {
            WakeConfidenceHapticTier.CONFIRMED_TRIGGER
        } else if (confidenceScore >= (threshold - 0.14f).coerceAtLeast(0.35f)) {
            WakeConfidenceHapticTier.PARTIAL_MATCH
        } else {
            return false
        }

        val now = clockMsProvider()
        val nowNanos = clockNanosProvider()
        val resolvedAudioNanos = if (audioSensorElapsedNanos > 0L) {
            audioSensorElapsedNanos
        } else {
            val deltaMs = (now - audioTriggerTimestampMs).coerceAtLeast(0L)
            (nowNanos - deltaMs * 1_000_000L).coerceAtLeast(1L)
        }
        com.example.voice.LocalKeywordSpotterEngine.recordLiveAudioConfidence(
            confidence = confidenceScore,
            sensitivityThreshold = threshold,
            transcript = matchedPhrase,
            sensorTimestampElapsedNanos = resolvedAudioNanos,
            timestampEpochMs = audioTriggerTimestampMs
        )
        if (!config.vibrationEnabled || !wakeEnabled || isSuppressedByQuietMode(context)) {
            recordDiagnosticEvent(
                audioTriggerAtMs = audioTriggerTimestampMs,
                hapticInitiatedAtMs = now,
                durationMs = 0L,
                syncOffsetMs = appliedSyncOffsetMs,
                stateMachinePhase = AudioStateMediator.voiceActivityState.value.name,
                eventType = "WAKE_${tier.name}",
                triggerLabel = matchedPhrase,
                confidenceScore = confidenceScore,
                confidenceTier = tier,
                peakAmplitude = 0,
                delivered = false,
                droppedReason = if (!wakeEnabled) "wake_haptic_disabled" else "quiet_or_master_off",
                audioSensorNanos = resolvedAudioNanos,
                hapticSensorNanos = nowNanos
            )
            return false
        }

        if (tier == WakeConfidenceHapticTier.PARTIAL_MATCH) {
            if (now - lastPartialTickMs in 0 until PARTIAL_MATCH_COOLDOWN_MS) {
                return false
            }
            lastPartialTickMs = now
            val (timings, amps) = scaleWaveformForDeviceAndProfile(
                context = context,
                baseTimingsMs = PARTIAL_MATCH_TIMINGS_MS,
                baseAmplitudes = PARTIAL_MATCH_AMPLITUDES,
                userIntensity = (config.effectiveVibrationIntensity * 0.75f).coerceAtLeast(0.15f),
                profile = config.activeProfile
            )
            val delivered = executeHardwareVibration(context, timings, amps, backgroundCapable = true)
            emitMagnitudeBurst(peakAmplitude = amps.maxOrNull() ?: 90, durationMs = timings.sum())
            recordDiagnosticEvent(
                audioTriggerAtMs = audioTriggerTimestampMs,
                hapticInitiatedAtMs = now,
                durationMs = timings.sum(),
                syncOffsetMs = appliedSyncOffsetMs,
                stateMachinePhase = "WAKE_PARTIAL_MATCH",
                eventType = "WAKE_PARTIAL_MATCH",
                triggerLabel = "$matchedPhrase (${(confidenceScore * 100).roundToInt()}%)",
                confidenceScore = confidenceScore,
                confidenceTier = tier,
                peakAmplitude = amps.maxOrNull() ?: 0,
                delivered = delivered,
                droppedReason = if (delivered) null else "no_vibrator_or_hal_drop",
                audioSensorNanos = resolvedAudioNanos,
                hapticSensorNanos = nowNanos
            )
            return delivered
        }

        // CONFIRMED_TRIGGER: check selected Rhythm Lab / custom recorded rhythm pattern first, otherwise profile/preset
        val activeCustomPair = if (config.useCustomWakeHapticPattern) config.effectiveCustomWakeWaveform else null
        val (rawTimings, rawAmps) = if (activeCustomPair != null) {
            activeCustomPair.first.toLongArray() to activeCustomPair.second.toIntArray()
        } else {
            val preset = config.activeProfile.wakeConfirmedPattern
            preset.timingsMs to preset.baseAmplitudes
        }
        val (scaledTimings, scaledAmps) = scaleWaveformForDeviceAndProfile(
            context = context,
            baseTimingsMs = rawTimings,
            baseAmplitudes = rawAmps,
            userIntensity = config.effectiveVibrationIntensity,
            profile = config.activeProfile
        )
        val delivered = executeHardwareVibration(context, scaledTimings, scaledAmps, backgroundCapable = true)
        val (_, resolvedColor) = config.resolveForWakeWord(matchedPhrase)
        HapticFeedbackManager.emitSynchronizedLightOnly(
            colorChoice = resolvedColor,
            pattern = config.activeProfile.wakeConfirmedPattern,
            triggerLabel = "Wake Confirmed: $matchedPhrase",
            intensity = (scaledAmps.maxOrNull() ?: 200) / 255f
        )
        emitMagnitudeBurst(peakAmplitude = scaledAmps.maxOrNull() ?: 220, durationMs = scaledTimings.sum())
        recordDiagnosticEvent(
            audioTriggerAtMs = audioTriggerTimestampMs,
            hapticInitiatedAtMs = now,
            durationMs = scaledTimings.sum(),
            syncOffsetMs = appliedSyncOffsetMs,
            stateMachinePhase = "WAKE_CONFIRMED",
            eventType = if (activeCustomPair != null) {
                "WAKE_CUSTOM_PATTERN"
            } else {
                "WAKE_CONFIRMED_${config.activeProfile.id.uppercase(Locale.US)}"
            },
            triggerLabel = "$matchedPhrase (${(confidenceScore * 100).roundToInt()}%)",
            confidenceScore = confidenceScore,
            confidenceTier = tier,
            peakAmplitude = scaledAmps.maxOrNull() ?: 0,
            delivered = delivered,
            droppedReason = if (delivered) null else "no_vibrator_or_hal_drop",
            audioSensorNanos = resolvedAudioNanos,
            hapticSensorNanos = nowNanos
        )
        return delivered
    }

    /**
     * Triggers dedicated tactile alert for `System Error` events when enabled in DataStore.
     */
    fun triggerSystemErrorHaptic(
        context: Context,
        errorReason: String,
        audioTriggerTimestampMs: Long = clockMsProvider()
    ): Boolean {
        HapticFeedbackManager.initContext(context)
        val config = HapticLightPreferenceRepository.configState.value
        val sysErrEnabled = config.systemErrorHapticEnabled &&
            AppSettingsManager.isSystemErrorHapticEnabled(context)
        val now = clockMsProvider()
        if (!config.vibrationEnabled || !sysErrEnabled || isSuppressedByQuietMode(context)) {
            recordDiagnosticEvent(
                audioTriggerAtMs = audioTriggerTimestampMs,
                hapticInitiatedAtMs = now,
                durationMs = 0L,
                syncOffsetMs = 0,
                stateMachinePhase = "ERROR",
                eventType = "SYSTEM_ERROR_SUPPRESSED",
                triggerLabel = errorReason,
                confidenceScore = 0f,
                confidenceTier = null,
                peakAmplitude = 0,
                delivered = false,
                droppedReason = if (!sysErrEnabled) "system_error_haptic_disabled" else "quiet_or_master_off"
            )
            return false
        }
        val profile = config.activeProfile
        val (scaledTimings, scaledAmps) = scaleWaveformForDeviceAndProfile(
            context = context,
            baseTimingsMs = profile.errorTimingsMs,
            baseAmplitudes = profile.errorAmplitudes,
            userIntensity = config.effectiveVibrationIntensity,
            profile = profile
        )
        val delivered = executeHardwareVibration(context, scaledTimings, scaledAmps, backgroundCapable = true)
        emitMagnitudeBurst(peakAmplitude = scaledAmps.maxOrNull() ?: 210, durationMs = scaledTimings.sum())
        recordDiagnosticEvent(
            audioTriggerAtMs = audioTriggerTimestampMs,
            hapticInitiatedAtMs = now,
            durationMs = scaledTimings.sum(),
            syncOffsetMs = 0,
            stateMachinePhase = "ERROR",
            eventType = "SYSTEM_ERROR",
            triggerLabel = errorReason,
            confidenceScore = 0f,
            confidenceTier = null,
            peakAmplitude = scaledAmps.maxOrNull() ?: 0,
            delivered = delivered,
            droppedReason = if (delivered) null else "no_vibrator_or_hal_drop"
        )
        return delivered
    }

    fun previewCustomWakeWaveform(
        context: Context,
        timingsMs: List<Long>,
        amplitudes: List<Int>
    ): Boolean {
        if (timingsMs.size < 2 || timingsMs.size != amplitudes.size) return false
        val config = HapticLightPreferenceRepository.configState.value
        val (scaledTimings, scaledAmps) = scaleWaveformForDeviceAndProfile(
            context = context,
            baseTimingsMs = timingsMs.toLongArray(),
            baseAmplitudes = amplitudes.toIntArray(),
            userIntensity = config.effectiveVibrationIntensity,
            profile = config.activeProfile
        )
        val delivered = executeHardwareVibration(context, scaledTimings, scaledAmps, backgroundCapable = false)
        emitMagnitudeBurst(peakAmplitude = scaledAmps.maxOrNull() ?: 200, durationMs = scaledTimings.sum())
        recordDiagnosticEvent(
            audioTriggerAtMs = clockMsProvider(),
            hapticInitiatedAtMs = clockMsProvider(),
            durationMs = scaledTimings.sum(),
            syncOffsetMs = config.hapticAudioSyncOffsetMs,
            stateMachinePhase = VoiceActivityState.IDLE.name,
            eventType = "CUSTOM_RHYTHM_PREVIEW",
            triggerLabel = "Custom Rhythm Pad Preview",
            confidenceScore = 1.0f,
            confidenceTier = WakeConfidenceHapticTier.CONFIRMED_TRIGGER,
            peakAmplitude = scaledAmps.maxOrNull() ?: 0,
            delivered = delivered,
            droppedReason = if (delivered) null else "no_vibrator"
        )
        return delivered
    }

    internal fun emitMagnitudeBurst(peakAmplitude: Int, durationMs: Long) {
        val normalized = (peakAmplitude.coerceIn(0, 255) / 255f).coerceIn(0f, 1f)
        _liveHapticMagnitude.value = normalized
        magnitudeDecayJob?.cancel()
        magnitudeDecayJob = scope.launch {
            val holdMs = durationMs.coerceIn(60L, 480L)
            delay(holdMs / 2)
            _liveHapticMagnitude.value = (normalized * 0.55f).coerceAtLeast(0f)
            delay(holdMs / 2 + 90L)
            _liveHapticMagnitude.value = 0f
        }
    }

    internal fun recordExternalDispatchTelemetry(
        triggerLabel: String,
        stateMachinePhase: String,
        durationMs: Long,
        peakAmplitude: Int,
        delivered: Boolean,
        syncOffsetMs: Int = HapticLightPreferenceRepository.configState.value.hapticAudioSyncOffsetMs,
        audioTriggerTimestampMs: Long? = null,
        audioSensorElapsedNanos: Long = 0L
    ) {
        val now = clockMsProvider()
        val nowNanos = clockNanosProvider()
        val resolvedAudioMs = audioTriggerTimestampMs ?: (now - syncOffsetMs.coerceAtLeast(0))
        val resolvedAudioNanos = if (audioSensorElapsedNanos > 0L) {
            audioSensorElapsedNanos
        } else {
            (nowNanos - (now - resolvedAudioMs).coerceAtLeast(0L) * 1_000_000L).coerceAtLeast(1L)
        }
        if (delivered && peakAmplitude > 0) {
            emitMagnitudeBurst(peakAmplitude, durationMs)
        }
        recordDiagnosticEvent(
            audioTriggerAtMs = resolvedAudioMs,
            hapticInitiatedAtMs = now,
            durationMs = durationMs,
            syncOffsetMs = syncOffsetMs,
            stateMachinePhase = stateMachinePhase,
            eventType = "STATE_TRANSITION",
            triggerLabel = triggerLabel,
            confidenceScore = com.example.voice.LocalKeywordSpotterEngine.telemetryState.value.combinedSpotterConfidence.let {
                if (it > 0f) it else 1f
            },
            confidenceTier = null,
            peakAmplitude = peakAmplitude,
            delivered = delivered,
            droppedReason = if (delivered) null else "suppressed_or_no_motor",
            audioSensorNanos = resolvedAudioNanos,
            hapticSensorNanos = nowNanos
        )
    }

    private fun recordDiagnosticEvent(
        audioTriggerAtMs: Long,
        hapticInitiatedAtMs: Long,
        durationMs: Long,
        syncOffsetMs: Int,
        stateMachinePhase: String,
        eventType: String,
        triggerLabel: String,
        confidenceScore: Float,
        confidenceTier: WakeConfidenceHapticTier?,
        peakAmplitude: Int,
        delivered: Boolean,
        droppedReason: String?,
        audioSensorNanos: Long = clockNanosProvider(),
        hapticSensorNanos: Long = clockNanosProvider()
    ) {
        val seq = ++sampleSeq
        val expectedHapticMs = audioTriggerAtMs + syncOffsetMs.coerceAtLeast(0)
        val jitterMs = (hapticInitiatedAtMs - expectedHapticMs).coerceAtLeast(0L)
        val rawNanosDeltaMs = if (audioSensorNanos > 0L && hapticSensorNanos > 0L) {
            (hapticSensorNanos - audioSensorNanos) / 1_000_000.0
        } else {
            (hapticInitiatedAtMs - audioTriggerAtMs).toDouble()
        }
        val syncSkewMs = rawNanosDeltaMs - syncOffsetMs.coerceAtLeast(0).toDouble()
        val sample = HapticStateTimelineSample(
            id = seq,
            timestampMs = hapticInitiatedAtMs,
            audioTriggerAtMs = audioTriggerAtMs,
            hapticInitiatedAtMs = hapticInitiatedAtMs,
            durationMs = durationMs,
            scheduledSyncOffsetMs = syncOffsetMs,
            actualMicroStutterDeltaMs = jitterMs,
            stateMachinePhase = stateMachinePhase,
            eventType = eventType,
            confidenceScore = confidenceScore,
            confidenceTier = confidenceTier,
            peakAmplitude = peakAmplitude,
            hardwareDelivered = delivered,
            droppedSignalReason = droppedReason,
            audioSensorElapsedNanos = audioSensorNanos,
            hapticSensorElapsedNanos = hapticSensorNanos,
            sensorSyncSkewMs = syncSkewMs
        )
        timelineDeque.addFirst(sample)
        while (timelineDeque.size > MAX_TIMELINE_SAMPLES) {
            timelineDeque.pollLast()
        }
        _recentStateTimeline.value = timelineDeque.toList()

        val envelopeSnapshot = rollingRmsEnvelope.toList().let { current ->
            if (current.size >= 8) current
            else List(16) { idx ->
                val centerDist = kotlin.math.abs(idx - 8) / 8f
                ((1f - centerDist * 0.7f) * confidenceScore.coerceIn(0.25f, 1f)).coerceIn(0.08f, 1f)
            }
        }
        val waveformRecord = TriggerWaveformStutterRecord(
            id = seq,
            triggerLabel = triggerLabel,
            audioTriggerTimestampMs = audioTriggerAtMs,
            hapticInitiatedTimestampMs = hapticInitiatedAtMs,
            hapticDurationMs = durationMs,
            confidenceScore = confidenceScore,
            waveformEnvelope = envelopeSnapshot,
            stateMachinePhase = stateMachinePhase,
            syncOffsetAppliedMs = syncOffsetMs,
            microStutterDetected = jitterMs > MICRO_STUTTER_THRESHOLD_MS,
            signalDropped = !delivered
        )
        waveformDeque.addFirst(waveformRecord)
        while (waveformDeque.size > MAX_WAVEFORM_RECORDS) {
            waveformDeque.pollLast()
        }
        _recentTriggerWaveforms.value = waveformDeque.toList()
    }

    internal fun executeHardwareVibration(
        context: Context?,
        timingsMs: LongArray,
        amplitudes: IntArray,
        backgroundCapable: Boolean
    ): Boolean {
        vibrateHookForTest?.let { hook ->
            return hook(timingsMs, amplitudes, backgroundCapable)
        }
        if (context == null || timingsMs.isEmpty()) return false
        return try {
            val vibrator = resolveVibrator(context) ?: return false
            if (!vibrator.hasVibrator()) return false
            val totalPositiveDuration = timingsMs.filterIndexed { idx, _ ->
                amplitudes.getOrElse(idx) { 0 } > 0
            }.sum().coerceAtLeast(20L)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val effect = if (vibrator.hasAmplitudeControl() && timingsMs.size == amplitudes.size && timingsMs.size > 1) {
                    VibrationEffect.createWaveform(timingsMs, amplitudes, -1)
                } else if (timingsMs.size > 2) {
                    VibrationEffect.createWaveform(timingsMs, -1)
                } else {
                    VibrationEffect.createOneShot(totalPositiveDuration, VibrationEffect.DEFAULT_AMPLITUDE)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val usage = if (backgroundCapable) {
                        VibrationAttributes.USAGE_COMMUNICATION_REQUEST
                    } else {
                        VibrationAttributes.USAGE_TOUCH
                    }
                    val attrs = VibrationAttributes.Builder().setUsage(usage).build()
                    vibrator.vibrate(effect, attrs)
                } else {
                    vibrator.vibrate(effect)
                }
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(totalPositiveDuration)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun resolveVibrator(context: Context?): Vibrator? {
        if (context == null) return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private fun isSuppressedByQuietMode(context: Context): Boolean {
        val quiet = runCatching { AppSettingsManager.isQuietModeEnabled(context) }.getOrDefault(false)
        val silent = runCatching {
            AppSettingsManager.getNotificationDeliveryMode(context) == NotificationDeliveryMode.SILENT
        }.getOrDefault(false)
        return quiet || silent
    }
}
