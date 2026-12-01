package com.example.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import com.example.profile.AcousticProfileSlot
import com.example.profile.AcousticProfileVaultManager
import com.example.profile.HardwareProfileOptimizerAndSyncManager
import com.example.profile.HardwareTargetKey
import com.example.profile.MicHardwareMutex
import com.example.util.WakeWordDataStoreManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class SensitivityWizardStep {
    IDLE,
    INTRO,
    QUIET_TEST,
    NOISY_TEST,
    ANALYZING,
    COMPLETE
}

@Immutable
data class SensitivityCalibrationWizardState(
    val isDialogOpen: Boolean = false,
    val currentStep: SensitivityWizardStep = SensitivityWizardStep.IDLE,
    val isSamplingActive: Boolean = false,
    val secondsRemaining: Int = 3,
    val progressFraction: Float = 0f,
    val liveRmsDbfs: Float = -62.0f,
    val quietFloorDbfs: Float? = null,
    val noisyFloorDbfs: Float? = null,
    val quietSkipped: Boolean = false,
    val noisySkipped: Boolean = false,
    val isMicBusyOrDenied: Boolean = false,
    val micStatusNote: String = "",
    val computedBaselineThreshold: Float = WakeSensitivityAiTuner.DEFAULT_SENSITIVITY,
    val computedBiasOffset: Float = 0.0f,
    val computedEffectiveThreshold: Float = WakeSensitivityAiTuner.DEFAULT_SENSITIVITY,
    val computedAiStatus: AiTuningStatus = AiTuningStatus.IDLE,
    val aiReasoning: String = "",
    val hardwareTarget: HardwareTargetKey = HardwareTargetKey.detectFromBuild()
)

/**
 * Automated AI Sensitivity Calibration Wizard engine.
 *
 * Strictly acquires [MicHardwareMutex] ONLY during each active 3-second quiet/noisy test
 * countdown and releases it unconditionally in `finally` on completion, Skip, dialog close,
 * or coroutine cancellation. Never spawns a background `AudioRecord` polling loop or
 * secondary wake-word detector.
 */
object SensitivityCalibrationWizardEngine {

    const val STEP_DURATION_SECONDS = 3
    private const val TICKS_PER_SECOND = 5
    private const val TOTAL_TICKS = STEP_DURATION_SECONDS * TICKS_PER_SECOND
    private const val DEFAULT_TICK_DELAY_MS = 200L
    private const val SAMPLE_RATE_HZ = 16_000
    private const val SAMPLES_PER_FRAME = 800

    private val wizardScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _wizardState = MutableStateFlow(SensitivityCalibrationWizardState())
    val wizardState: StateFlow<SensitivityCalibrationWizardState> = _wizardState.asStateFlow()

    private var activeSamplingJob: Job? = null

    @Volatile
    private var sampleProviderForTest: ((SensitivityWizardStep) -> Float)? = null

    @Volatile
    private var tickDelayMsForTest: Long = DEFAULT_TICK_DELAY_MS

    fun configureForTest(
        sampleProvider: ((SensitivityWizardStep) -> Float)? = null,
        tickDelayMs: Long = DEFAULT_TICK_DELAY_MS
    ) {
        sampleProviderForTest = sampleProvider
        tickDelayMsForTest = tickDelayMs.coerceAtLeast(1L)
    }

    fun resetForTest() {
        cancelAndClose()
        sampleProviderForTest = null
        tickDelayMsForTest = DEFAULT_TICK_DELAY_MS
        _wizardState.value = SensitivityCalibrationWizardState()
    }

    fun openWizard(context: Context, startImmediately: Boolean = false) {
        activeSamplingJob?.cancel()
        activeSamplingJob = null
        MicHardwareMutex.releaseSafely()
        val appCtx = context.applicationContext ?: context
        val swDp = appCtx.resources?.configuration?.smallestScreenWidthDp ?: 412
        val hwTarget = HardwareProfileOptimizerAndSyncManager.activeEnvelope.value.hardwareKey
            .takeIf { it != HardwareTargetKey.GENERAL_ANDROID }
            ?: HardwareTargetKey.detectFromBuild(smallestScreenWidthDp = swDp)
        val initialStep = if (startImmediately) {
            SensitivityWizardStep.QUIET_TEST
        } else {
            SensitivityWizardStep.INTRO
        }
        _wizardState.value = SensitivityCalibrationWizardState(
            isDialogOpen = true,
            currentStep = initialStep,
            isSamplingActive = false,
            secondsRemaining = STEP_DURATION_SECONDS,
            progressFraction = 0f,
            liveRmsDbfs = -62.0f,
            hardwareTarget = hwTarget
        )
    }

    fun advanceFromIntro(context: Context, autoStartQuietTest: Boolean = true) {
        _wizardState.value = _wizardState.value.copy(
            isDialogOpen = true,
            currentStep = SensitivityWizardStep.QUIET_TEST,
            isSamplingActive = false,
            secondsRemaining = STEP_DURATION_SECONDS,
            progressFraction = 0f,
            micStatusNote = ""
        )
        if (autoStartQuietTest) {
            startCurrentStepCountdown(context)
        }
    }

    fun startCurrentStepCountdown(context: Context) {
        val current = _wizardState.value
        val step = current.currentStep
        if (step != SensitivityWizardStep.QUIET_TEST && step != SensitivityWizardStep.NOISY_TEST) {
            return
        }
        val appCtx = context.applicationContext ?: context
        activeSamplingJob?.cancel()
        activeSamplingJob = wizardScope.launch {
            runThreeSecondSamplingStep(appCtx, step)
        }
    }

    fun skipCurrentStep(context: Context) {
        val appCtx = context.applicationContext ?: context
        val step = _wizardState.value.currentStep
        activeSamplingJob?.cancel()
        activeSamplingJob = null
        MicHardwareMutex.releaseSafely()

        when (step) {
            SensitivityWizardStep.INTRO,
            SensitivityWizardStep.QUIET_TEST -> {
                _wizardState.value = _wizardState.value.copy(
                    currentStep = SensitivityWizardStep.NOISY_TEST,
                    isSamplingActive = false,
                    secondsRemaining = STEP_DURATION_SECONDS,
                    progressFraction = 0f,
                    quietSkipped = true,
                    quietFloorDbfs = _wizardState.value.quietFloorDbfs ?: -62.0f,
                    micStatusNote = "Quiet test skipped — using ambient baseline (-62 dBFS)."
                )
            }
            SensitivityWizardStep.NOISY_TEST -> {
                _wizardState.value = _wizardState.value.copy(
                    currentStep = SensitivityWizardStep.ANALYZING,
                    isSamplingActive = false,
                    secondsRemaining = 0,
                    progressFraction = 1f,
                    noisySkipped = true,
                    noisyFloorDbfs = _wizardState.value.noisyFloorDbfs ?: -38.0f,
                    micStatusNote = "Noisy test skipped — synthesizing AI sensitivity profile."
                )
                activeSamplingJob = wizardScope.launch {
                    synthesizeAndApplyProfile(appCtx)
                }
            }
            else -> Unit
        }
    }

    fun cancelAndClose() {
        activeSamplingJob?.cancel()
        activeSamplingJob = null
        MicHardwareMutex.releaseSafely()
        _wizardState.value = _wizardState.value.copy(
            isDialogOpen = false,
            currentStep = SensitivityWizardStep.IDLE,
            isSamplingActive = false,
            secondsRemaining = STEP_DURATION_SECONDS,
            progressFraction = 0f
        )
    }

    private suspend fun runThreeSecondSamplingStep(
        context: Context,
        step: SensitivityWizardStep
    ) {
        val stepDefaultDbfs = if (step == SensitivityWizardStep.QUIET_TEST) -62.0f else -38.0f
        val samples = mutableListOf<Float>()
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val audioModeOk = audioManager == null || audioManager.mode == AudioManager.MODE_NORMAL
        val testProvider = sampleProviderForTest
        val acquireMutex = testProvider != null || (hasPerm && audioModeOk)
        val gotMutex = if (acquireMutex) MicHardwareMutex.tryAcquire() else false

        var recorder: AudioRecord? = null
        var usingTelemetryFallback = !gotMutex || !hasPerm || !audioModeOk
        var statusNote = when {
            !hasPerm -> "Microphone permission not granted — estimating from hardware profile."
            !audioModeOk -> "Audio route busy in call — using hardware baseline."
            !gotMutex -> "Microphone currently busy — using live telemetry fallback."
            else -> ""
        }

        _wizardState.value = _wizardState.value.copy(
            isSamplingActive = true,
            secondsRemaining = STEP_DURATION_SECONDS,
            progressFraction = 0f,
            isMicBusyOrDenied = usingTelemetryFallback,
            micStatusNote = statusNote
        )

        try {
            if (gotMutex && testProvider == null && hasPerm && audioModeOk) {
                recorder = withContext(Dispatchers.IO) {
                    runCatching {
                        val minBufBytes = AudioRecord.getMinBufferSize(
                            SAMPLE_RATE_HZ,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT
                        ).coerceAtLeast(SAMPLES_PER_FRAME * 4)
                        val rec = AudioRecord(
                            MediaRecorder.AudioSource.VOICE_RECOGNITION,
                            SAMPLE_RATE_HZ,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            minBufBytes
                        )
                        if (rec.state != AudioRecord.STATE_INITIALIZED) {
                            rec.release()
                            null
                        } else {
                            if (audioManager != null) {
                                val builtIn = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                                if (builtIn != null) {
                                    runCatching { rec.setPreferredDevice(builtIn) }
                                }
                            }
                            rec.startRecording()
                            rec
                        }
                    }.getOrNull()
                }
                if (recorder == null) {
                    usingTelemetryFallback = true
                    statusNote = "Hardware mic unavailable — using acoustic baseline estimate."
                    _wizardState.value = _wizardState.value.copy(
                        isMicBusyOrDenied = true,
                        micStatusNote = statusNote
                    )
                }
            }

            val delayPerTick = tickDelayMsForTest
            for (tick in 1..TOTAL_TICKS) {
                val frameDbfs = when {
                    testProvider != null -> testProvider.invoke(step)
                    recorder != null -> withContext(Dispatchers.IO) {
                        readFrameDbfs(recorder)
                    } ?: stepDefaultDbfs
                    else -> {
                        val eqDb = AcousticProfileVaultManager.liveTelemetry.value.rollingP20AmbientEqDb
                        val estDbfs = ((eqDb - 68.0f) / 0.68f).coerceIn(-82.0f, -15.0f)
                        if (step == SensitivityWizardStep.QUIET_TEST) {
                            estDbfs.coerceAtMost(-48.0f)
                        } else {
                            maxOf(estDbfs, -40.0f)
                        }
                    }
                }.let { if (it.isFinite()) it.coerceIn(-90.0f, -5.0f) else stepDefaultDbfs }

                samples.add(frameDbfs)
                val remaining = (((TOTAL_TICKS - tick) + TICKS_PER_SECOND - 1) / TICKS_PER_SECOND)
                    .coerceIn(0, STEP_DURATION_SECONDS)
                _wizardState.value = _wizardState.value.copy(
                    secondsRemaining = remaining,
                    progressFraction = tick.toFloat() / TOTAL_TICKS.toFloat(),
                    liveRmsDbfs = frameDbfs
                )
                delay(delayPerTick)
            }

            val measuredFloor = if (samples.isNotEmpty()) {
                val sorted = samples.sorted()
                val idx = if (step == SensitivityWizardStep.QUIET_TEST) {
                    ((sorted.size - 1) * 0.40f).toInt().coerceIn(0, sorted.lastIndex)
                } else {
                    ((sorted.size - 1) * 0.70f).toInt().coerceIn(0, sorted.lastIndex)
                }
                sorted[idx]
            } else {
                stepDefaultDbfs
            }

            if (step == SensitivityWizardStep.QUIET_TEST) {
                _wizardState.value = _wizardState.value.copy(
                    currentStep = SensitivityWizardStep.NOISY_TEST,
                    isSamplingActive = false,
                    secondsRemaining = STEP_DURATION_SECONDS,
                    progressFraction = 0f,
                    quietFloorDbfs = measuredFloor,
                    quietSkipped = false,
                    micStatusNote = statusNote
                )
            } else {
                _wizardState.value = _wizardState.value.copy(
                    currentStep = SensitivityWizardStep.ANALYZING,
                    isSamplingActive = false,
                    secondsRemaining = 0,
                    progressFraction = 1f,
                    noisyFloorDbfs = measuredFloor,
                    noisySkipped = false,
                    micStatusNote = statusNote
                )
                synthesizeAndApplyProfile(context)
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
            if (gotMutex) {
                MicHardwareMutex.releaseSafely()
            }
        }
    }

    private fun readFrameDbfs(recorder: AudioRecord): Float? {
        val chunk = ShortArray(SAMPLES_PER_FRAME)
        val read = recorder.read(chunk, 0, chunk.size)
        if (read <= 0) return null
        var sumSquares = 0.0
        for (i in 0 until read) {
            val d = chunk[i].toDouble()
            sumSquares += d * d
        }
        val rms = sqrt(sumSquares / read.toDouble())
        val db = 20.0 * log10((rms / 32768.0).coerceAtLeast(1e-6))
        return if (db.isFinite()) db.toFloat() else null
    }

    internal suspend fun synthesizeAndApplyProfile(context: Context) {
        val appCtx = context.applicationContext ?: context
        val state = _wizardState.value
        val quietDbfs = (state.quietFloorDbfs ?: -62.0f).coerceIn(-90.0f, -5.0f)
        val noisyDbfs = (state.noisyFloorDbfs ?: -38.0f).coerceIn(-90.0f, -5.0f)
        val quietEqDb = AcousticProfileVaultManager.mapToEquivalentRoomDb(quietDbfs, isDbfsInput = true)
        val noisyEqDb = AcousticProfileVaultManager.mapToEquivalentRoomDb(noisyDbfs, isDbfsInput = true)

        val currentConfig = WakeWordDataStoreManager.wakeSensitivityConfigState.value
        val baseDigest = WakeSensitivityAiTuner.buildTelemetryDigest(appCtx, currentConfig)
        val wizardDigest = baseDigest.copy(
            rollingAmbientP20EqDb = quietEqDb,
            hardwareTarget = state.hardwareTarget
        )

        val outcome = WakeSensitivityAiTuner.tuneSensitivity(wizardDigest)
        val ruleRec = WakeSensitivityAiTuner.computeOnDeviceRuleRecommendation(wizardDigest)

        val dynamicSpreadDb = (noisyDbfs - quietDbfs).coerceAtLeast(0f)
        val rawBiasOffset = computeSuggestedBiasOffset(
            quietFloorDbfs = quietDbfs,
            noisyFloorDbfs = noisyDbfs,
            dynamicSpreadDb = dynamicSpreadDb,
            hardwareTarget = state.hardwareTarget
        )
        val roundedBiasOffset = ((rawBiasOffset * 100f).roundToInt() / 100f).coerceIn(
            WakeSensitivityAiTuner.MIN_BIAS_OFFSET,
            WakeSensitivityAiTuner.MAX_BIAS_OFFSET
        )

        val (baselineThreshold, aiStatus, reasoning) = when (outcome) {
            is AiTuningOutcome.Success -> Triple(
                outcome.recommendedThreshold,
                AiTuningStatus.AI_APPLIED,
                outcome.reasoningSummary
            )
            is AiTuningOutcome.HeldLastKnownGood -> {
                val chosenBase = if (currentConfig.lastCalibratedEpochMs <= 0L) {
                    ruleRec.recommendedThreshold
                } else {
                    outcome.heldThreshold
                }
                val summary = if (currentConfig.lastCalibratedEpochMs <= 0L) {
                    "Baseline ${(chosenBase * 100f).roundToInt()}% set from quiet (${quietDbfs.roundToInt()} dBFS) & noisy (${noisyDbfs.roundToInt()} dBFS) room checks (${outcome.status.badgeLabel})."
                } else {
                    outcome.reasonMessage
                }
                Triple(chosenBase, outcome.status, summary)
            }
        }

        val nowMs = System.currentTimeMillis()
        val updatedConfig = currentConfig.copy(
            aiAutoEnabled = true,
            aiTargetThreshold = baselineThreshold,
            aiBiasOffset = roundedBiasOffset,
            lastWorkingCalibratedThreshold = baselineThreshold,
            tuningStatus = aiStatus,
            lastReasoningSummary = reasoning,
            lastCalibratedEpochMs = nowMs,
            lastFailureMessage = null
        ).sanitized()

        val isDevSlot = AcousticProfileVaultManager.activeVault.value.activeSlot == AcousticProfileSlot.DEVELOPER
        WakeWordDataStoreManager.saveWakeSensitivityConfig(
            context = appCtx,
            config = updatedConfig,
            isDeveloperSlotActive = isDevSlot
        )
        WakeWordDataStoreManager.saveSensitivityWizardCompletion(
            context = appCtx,
            quietFloorDbfs = quietDbfs,
            noisyFloorDbfs = noisyDbfs,
            suggestedBiasOffset = roundedBiasOffset,
            completedAtEpochMs = nowMs
        )

        if (!state.quietSkipped) {
            AcousticProfileVaultManager.recordSlotCalibrationOutcome(
                context = appCtx,
                measuredEqDb = quietEqDb.coerceAtMost(37.0f),
                recommendedGateDbfs = (quietDbfs + 8.0f).coerceIn(-65.0f, -12.0f),
                silenceThresholdMs = 3500L,
                sampleDurationMs = 3000L,
                baselineStdDevDb = 1.8f,
                impulseSpikeRatio = 0.0f,
                nowEpochMs = nowMs
            )
        }
        if (!state.noisySkipped) {
            AcousticProfileVaultManager.recordSlotCalibrationOutcome(
                context = appCtx,
                measuredEqDb = maxOf(noisyEqDb, 43.0f),
                recommendedGateDbfs = (noisyDbfs + 11.0f).coerceIn(-65.0f, -12.0f),
                silenceThresholdMs = 3000L,
                sampleDurationMs = 3000L,
                baselineStdDevDb = 2.5f,
                impulseSpikeRatio = 0.0f,
                nowEpochMs = nowMs
            )
        }

        val effective = updatedConfig.resolveEffectiveThreshold(isDevSlot)
        _wizardState.value = _wizardState.value.copy(
            currentStep = SensitivityWizardStep.COMPLETE,
            isSamplingActive = false,
            secondsRemaining = 0,
            progressFraction = 1f,
            quietFloorDbfs = quietDbfs,
            noisyFloorDbfs = noisyDbfs,
            computedBaselineThreshold = baselineThreshold,
            computedBiasOffset = roundedBiasOffset,
            computedEffectiveThreshold = effective,
            computedAiStatus = aiStatus,
            aiReasoning = reasoning
        )
    }

    internal fun computeSuggestedBiasOffset(
        quietFloorDbfs: Float,
        noisyFloorDbfs: Float,
        dynamicSpreadDb: Float,
        hardwareTarget: HardwareTargetKey
    ): Float {
        var offset = when {
            noisyFloorDbfs >= -28.0f || dynamicSpreadDb < 10.0f -> 0.05f
            noisyFloorDbfs >= -34.0f -> 0.03f
            quietFloorDbfs <= -60.0f && noisyFloorDbfs <= -40.0f -> -0.04f
            quietFloorDbfs <= -54.0f -> -0.02f
            else -> 0.0f
        }
        if (hardwareTarget == HardwareTargetKey.LENOVO_TB336FU) {
            offset -= 0.01f
        } else if (hardwareTarget == HardwareTargetKey.SAMSUNG_SM_N981U && noisyFloorDbfs >= -35.0f) {
            offset += 0.01f
        }
        return offset.coerceIn(
            WakeSensitivityAiTuner.MIN_BIAS_OFFSET,
            WakeSensitivityAiTuner.MAX_BIAS_OFFSET
        )
    }
}
