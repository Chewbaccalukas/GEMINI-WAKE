package com.example.profile

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Shared non-blocking hardware mutex ensuring idle room-noise calibration never collides with
 * active `SpeechRecognizer` dictation, `WakeWordVoiceService` keyword loops, or snippet capture.
 */
object MicHardwareMutex {
    private val mutex = Mutex()

    fun tryAcquire(): Boolean = mutex.tryLock()

    fun isLocked(): Boolean = mutex.isLocked

    fun releaseSafely() {
        try {
            if (mutex.isLocked) {
                mutex.unlock()
            }
        } catch (_: IllegalStateException) {
        }
    }
}

enum class CalibrationStatus {
    SUCCESS,
    CALIBRATION_ABORTED_MIC_BUSY,
    CALIBRATION_ABORTED_MIC_SILENCED,
    CALIBRATION_ABORTED_IMPULSE_NOISE,
    CALIBRATION_SKIPPED_BLACKLISTED,
    CALIBRATION_NO_CHANGE_NEEDED
}

data class CalibrationAnalysisResult(
    val status: CalibrationStatus,
    val measuredFloorDbfs: Float,
    val medianSubFrameDbfs: Float,
    val p75SubFrameDbfs: Float,
    val zeroSampleRatio: Float,
    val impulseSpikeFrameCount: Int,
    val recommendedParameters: DeviceProfileParameters,
    val deltaHash: String,
    val retryAfterMs: Long = 0L,
    val summary: String
)

object AcousticRoomNoiseCalibrator {
    const val SAMPLE_RATE_HZ = 16_000
    const val SUB_FRAME_COUNT = 30
    const val SUB_FRAME_DURATION_MS = 50L
    const val SAMPLES_PER_SUB_FRAME_16KHZ = 800 // 50ms @ 16kHz PCM16 mono
    const val TOTAL_CALIBRATION_SAMPLES_16KHZ = SUB_FRAME_COUNT * SAMPLES_PER_SUB_FRAME_16KHZ // 1.5s = 24,000 samples

    const val SILENCED_ZERO_SAMPLE_RATIO_THRESHOLD = 0.50
    const val SILENCED_DBFS_FLOOR = -85.0
    const val IMPULSE_SPIKE_OVER_MEDIAN_DB = 12.0
    const val IMPULSE_MAX_SPIKE_FRAME_FRACTION = 0.25 // > 25% (> 7 of 30 frames) = transient bark/slam

    const val MAX_SINGLE_STEP_RMS_DB = 4.0f
    const val MAX_SINGLE_STEP_SILENCE_MS = 300L
    const val IMPULSE_RETRY_DELAY_MS = 15_000L

    /**
     * Pure-Kotlin deterministic DSP analyzer for `30 × 50ms` (`1.5s`) PCM16 `ShortArray` sub-frames:
     * 1. Widens every `Short` sample `s` via `s.toDouble()` BEFORE `d * d` (`Short.MIN_VALUE = -32768` safe, zero overflow, never `NaN`).
     * 2. Rejects OS-silenced / Samsung Privacy-Toggle muted streams (`> 50%` exact `0` samples OR `dBFS < -85.0 dB`).
     * 3. Rejects dog barks, door slams, and coughs (`> 25%` of `50ms` sub-frames exceeding `median + 12 dB`) and schedules a `15s` retry.
     * 4. Estimates steady ambient floor from `P50–P75` sub-frames and clamps single-step deltas to `±4.0 dB` and `±300 ms`.
     */
    fun analyzeThirtySubFramesPcm16(
        frames: List<ShortArray>,
        currentParams: DeviceProfileParameters,
        roomIntent: RoomAcousticsIntent = RoomAcousticsIntent.QUIET_HOME_OFFICE,
        blacklistedHashes: Set<String> = emptySet()
    ): CalibrationAnalysisResult {
        val safeBase = currentParams.sanitizeFinite()
        if (frames.isEmpty()) {
            return CalibrationAnalysisResult(
                status = CalibrationStatus.CALIBRATION_ABORTED_MIC_SILENCED,
                measuredFloorDbfs = -96.0f,
                medianSubFrameDbfs = -96.0f,
                p75SubFrameDbfs = -96.0f,
                zeroSampleRatio = 1.0f,
                impulseSpikeFrameCount = 0,
                recommendedParameters = safeBase,
                deltaHash = "",
                summary = "Calibration aborted: empty audio buffer."
            )
        }

        var totalSamples = 0L
        var zeroSamples = 0L
        var totalSumSquares = 0.0
        val subFrameDbfs = ArrayList<Double>(frames.size)

        for (frame in frames) {
            if (frame.isEmpty()) continue
            var frameSumSquares = 0.0
            for (i in frame.indices) {
                val sampleShort = frame[i]
                if (sampleShort.toInt() == 0) {
                    zeroSamples++
                }
                val d = sampleShort.toDouble()
                val sq = d * d
                frameSumSquares += sq
                totalSumSquares += sq
            }
            totalSamples += frame.size.toLong()
            val frameRms = sqrt(frameSumSquares / frame.size.toDouble())
            val frameDb = 20.0 * log10((frameRms / 32768.0).coerceAtLeast(1e-6))
            subFrameDbfs.add(if (frameDb.isFinite()) frameDb else -96.0)
        }

        if (totalSamples <= 0L || subFrameDbfs.isEmpty()) {
            return CalibrationAnalysisResult(
                status = CalibrationStatus.CALIBRATION_ABORTED_MIC_SILENCED,
                measuredFloorDbfs = -96.0f,
                medianSubFrameDbfs = -96.0f,
                p75SubFrameDbfs = -96.0f,
                zeroSampleRatio = 1.0f,
                impulseSpikeFrameCount = 0,
                recommendedParameters = safeBase,
                deltaHash = "",
                summary = "Calibration aborted: zero samples captured."
            )
        }

        val zeroRatio = zeroSamples.toDouble() / totalSamples.toDouble()
        val overallRms = sqrt(totalSumSquares / totalSamples.toDouble())
        val overallDbfs = (20.0 * log10((overallRms / 32768.0).coerceAtLeast(1e-6))).let {
            if (it.isFinite()) it else -96.0
        }

        val sortedDb = subFrameDbfs.sorted()
        val p50Index = ((sortedDb.size - 1) * 0.50).toInt().coerceIn(0, sortedDb.lastIndex)
        val p75Index = ((sortedDb.size - 1) * 0.75).toInt().coerceIn(0, sortedDb.lastIndex)
        val medianDb = sortedDb[p50Index]
        val p75Db = sortedDb[p75Index]

        if (zeroRatio > SILENCED_ZERO_SAMPLE_RATIO_THRESHOLD || overallDbfs < SILENCED_DBFS_FLOOR) {
            return CalibrationAnalysisResult(
                status = CalibrationStatus.CALIBRATION_ABORTED_MIC_SILENCED,
                measuredFloorDbfs = overallDbfs.toFloat(),
                medianSubFrameDbfs = medianDb.toFloat(),
                p75SubFrameDbfs = p75Db.toFloat(),
                zeroSampleRatio = zeroRatio.toFloat(),
                impulseSpikeFrameCount = 0,
                recommendedParameters = safeBase,
                deltaHash = "",
                summary = "Calibration aborted: microphone stream muted or OS-silenced (zeroRatio=${"%.0f".format(zeroRatio * 100)}%, floor=${"%.1f".format(overallDbfs)} dBFS)."
            )
        }

        val spikeThresholdDb = medianDb + IMPULSE_SPIKE_OVER_MEDIAN_DB
        val impulseSpikeFrames = subFrameDbfs.count { it > spikeThresholdDb }
        if (impulseSpikeFrames.toDouble() > subFrameDbfs.size.toDouble() * IMPULSE_MAX_SPIKE_FRAME_FRACTION) {
            return CalibrationAnalysisResult(
                status = CalibrationStatus.CALIBRATION_ABORTED_IMPULSE_NOISE,
                measuredFloorDbfs = overallDbfs.toFloat(),
                medianSubFrameDbfs = medianDb.toFloat(),
                p75SubFrameDbfs = p75Db.toFloat(),
                zeroSampleRatio = zeroRatio.toFloat(),
                impulseSpikeFrameCount = impulseSpikeFrames,
                recommendedParameters = safeBase,
                deltaHash = "",
                retryAfterMs = IMPULSE_RETRY_DELAY_MS,
                summary = "Transient impulse/bark burst rejected ($impulseSpikeFrames/${subFrameDbfs.size} sub-frames > +12 dB over median); retrying in 15s."
            )
        }

        val steadyBand = sortedDb.subList(p50Index, (p75Index + 1).coerceAtMost(sortedDb.size))
        val steadyFloorDb = steadyBand.average().let { if (it.isFinite()) it.toFloat() else medianDb.toFloat() }

        val gateHeadroomDb = when (roomIntent) {
            RoomAcousticsIntent.QUIET_HOME_OFFICE -> 8.0f
            RoomAcousticsIntent.STEADY_FAN_HVAC -> 11.0f
            RoomAcousticsIntent.LIVELY_MULTI_SPEAKER -> 13.0f
        }
        val rawTargetGateDb = (steadyFloorDb + gateHeadroomDb).coerceIn(-65.0f, -12.0f)
        val clampedGateDelta = (rawTargetGateDb - safeBase.rmsNoiseGateDb)
            .coerceIn(-MAX_SINGLE_STEP_RMS_DB, MAX_SINGLE_STEP_RMS_DB)
        val nextGateDb = (safeBase.rmsNoiseGateDb + clampedGateDelta).coerceIn(-90.0f, 24.0f)

        val nextSilenceMs = if (safeBase.silenceThresholdMs == 0L) {
            0L // Preserve explicit manual-send / disabled silence timeout
        } else {
            val rawTargetSilenceMs = when {
                steadyFloorDb > -35.0f -> 3000L
                steadyFloorDb < -52.0f -> 4000L
                else -> 3500L
            }
            val clampedSilenceDelta = (rawTargetSilenceMs - safeBase.silenceThresholdMs)
                .coerceIn(-MAX_SINGLE_STEP_SILENCE_MS, MAX_SINGLE_STEP_SILENCE_MS)
            HardwareProfileModels.clampSilenceThresholdMs(safeBase.silenceThresholdMs + clampedSilenceDelta)
        }

        val proposed = safeBase.copy(
            rmsNoiseGateDb = nextGateDb,
            silenceThresholdMs = nextSilenceMs
        ).sanitizeFinite()

        val deltaHash = HardwareProfileModels.computeDeltaHash(safeBase, proposed)
        if (deltaHash in blacklistedHashes) {
            return CalibrationAnalysisResult(
                status = CalibrationStatus.CALIBRATION_SKIPPED_BLACKLISTED,
                measuredFloorDbfs = steadyFloorDb,
                medianSubFrameDbfs = medianDb.toFloat(),
                p75SubFrameDbfs = p75Db.toFloat(),
                zeroSampleRatio = zeroRatio.toFloat(),
                impulseSpikeFrameCount = impulseSpikeFrames,
                recommendedParameters = safeBase,
                deltaHash = deltaHash,
                summary = "Skipped candidate tuning ($deltaHash): previously rolled back & blacklisted."
            )
        }

        val gateDiff = abs(proposed.rmsNoiseGateDb - safeBase.rmsNoiseGateDb)
        val silDiff = abs(proposed.silenceThresholdMs - safeBase.silenceThresholdMs)
        if (gateDiff < 0.25f && silDiff < 50L) {
            return CalibrationAnalysisResult(
                status = CalibrationStatus.CALIBRATION_NO_CHANGE_NEEDED,
                measuredFloorDbfs = steadyFloorDb,
                medianSubFrameDbfs = medianDb.toFloat(),
                p75SubFrameDbfs = p75Db.toFloat(),
                zeroSampleRatio = zeroRatio.toFloat(),
                impulseSpikeFrameCount = impulseSpikeFrames,
                recommendedParameters = safeBase,
                deltaHash = deltaHash,
                summary = "Ambient floor steady at ${"%.1f".format(steadyFloorDb)} dBFS — active parameters already optimal."
            )
        }

        return CalibrationAnalysisResult(
            status = CalibrationStatus.SUCCESS,
            measuredFloorDbfs = steadyFloorDb,
            medianSubFrameDbfs = medianDb.toFloat(),
            p75SubFrameDbfs = p75Db.toFloat(),
            zeroSampleRatio = zeroRatio.toFloat(),
            impulseSpikeFrameCount = impulseSpikeFrames,
            recommendedParameters = proposed,
            deltaHash = deltaHash,
            summary = "Calibrated steady floor ${"%.1f".format(steadyFloorDb)} dBFS -> gate ${"%.1f".format(proposed.rmsNoiseGateDb)} dB, silence ${proposed.silenceThresholdMs}ms."
        )
    }

    /**
     * Splits a contiguous PCM16 sample array into `30 × 50ms` (`800` samples @ 16kHz) sub-frames.
     */
    fun sliceIntoSubFrames(
        contiguousPcm16: ShortArray,
        samplesPerSubFrame: Int = SAMPLES_PER_SUB_FRAME_16KHZ
    ): List<ShortArray> {
        if (contiguousPcm16.isEmpty() || samplesPerSubFrame <= 0) return emptyList()
        val frames = ArrayList<ShortArray>()
        var offset = 0
        while (offset < contiguousPcm16.size) {
            val end = (offset + samplesPerSubFrame).coerceAtMost(contiguousPcm16.size)
            frames.add(contiguousPcm16.copyOfRange(offset, end))
            offset = end
        }
        return frames
    }

    /**
     * Captures a live `1.5s` (`30 × 50ms`) idle room-noise sample strictly when:
     * - `RECORD_AUDIO` is granted,
     * - [MicHardwareMutex.tryAcquire] succeeds without blocking,
     * - `AudioManager.mode == AudioManager.MODE_NORMAL` (no phone/VoIP call),
     * - `[isVoicePipelineBusy]` is `false`, and
     * - `AudioRecord.activeRecordingConfiguration?.isClientSilenced` is NOT `true` on API 29+.
     */
    suspend fun captureAndAnalyzeIdleRoomNoise(
        context: Context,
        envelope: DeviceProfileEnvelope,
        isVoicePipelineBusy: () -> Boolean = { false }
    ): CalibrationAnalysisResult = withContext(Dispatchers.IO) {
        val currentParams = envelope.activeParameters.sanitizeFinite(envelope.hardwareKey)
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm || isVoicePipelineBusy()) {
            return@withContext CalibrationAnalysisResult(
                status = CalibrationStatus.CALIBRATION_ABORTED_MIC_BUSY,
                measuredFloorDbfs = -96.0f,
                medianSubFrameDbfs = -96.0f,
                p75SubFrameDbfs = -96.0f,
                zeroSampleRatio = 0f,
                impulseSpikeFrameCount = 0,
                recommendedParameters = currentParams,
                deltaHash = "",
                summary = if (!hasPerm) "Calibration aborted: RECORD_AUDIO not granted." else "Calibration aborted: voice pipeline active."
            )
        }

        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (audioManager != null && audioManager.mode != AudioManager.MODE_NORMAL) {
            return@withContext CalibrationAnalysisResult(
                status = CalibrationStatus.CALIBRATION_ABORTED_MIC_BUSY,
                measuredFloorDbfs = -96.0f,
                medianSubFrameDbfs = -96.0f,
                p75SubFrameDbfs = -96.0f,
                zeroSampleRatio = 0f,
                impulseSpikeFrameCount = 0,
                recommendedParameters = currentParams,
                deltaHash = "",
                summary = "Calibration aborted: AudioManager in call/communication mode (${audioManager.mode})."
            )
        }

        if (!MicHardwareMutex.tryAcquire()) {
            return@withContext CalibrationAnalysisResult(
                status = CalibrationStatus.CALIBRATION_ABORTED_MIC_BUSY,
                measuredFloorDbfs = -96.0f,
                medianSubFrameDbfs = -96.0f,
                p75SubFrameDbfs = -96.0f,
                zeroSampleRatio = 0f,
                impulseSpikeFrameCount = 0,
                recommendedParameters = currentParams,
                deltaHash = "",
                summary = "Calibration aborted: MicHardwareMutex busy."
            )
        }

        var recorder: AudioRecord? = null
        try {
            val minBufBytes = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(SAMPLES_PER_SUB_FRAME_16KHZ * 4)

            recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBufBytes
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                return@withContext CalibrationAnalysisResult(
                    status = CalibrationStatus.CALIBRATION_ABORTED_MIC_BUSY,
                    measuredFloorDbfs = -96.0f,
                    medianSubFrameDbfs = -96.0f,
                    p75SubFrameDbfs = -96.0f,
                    zeroSampleRatio = 0f,
                    impulseSpikeFrameCount = 0,
                    recommendedParameters = currentParams,
                    deltaHash = "",
                    summary = "Calibration aborted: AudioRecord failed to initialize."
                )
            }

            // Pin built-in mic when preferBuiltInMic is enabled so Bluetooth HFP noise does not skew chassis profile
            if (currentParams.preferBuiltInMic && audioManager != null) {
                val builtIn = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                if (builtIn != null) {
                    runCatching { recorder.setPreferredDevice(builtIn) }
                }
            }

            recorder.startRecording()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val isSilenced = runCatching {
                    recorder.activeRecordingConfiguration?.isClientSilenced == true
                }.getOrDefault(false)
                if (isSilenced) {
                    return@withContext CalibrationAnalysisResult(
                        status = CalibrationStatus.CALIBRATION_ABORTED_MIC_SILENCED,
                        measuredFloorDbfs = -96.0f,
                        medianSubFrameDbfs = -96.0f,
                        p75SubFrameDbfs = -96.0f,
                        zeroSampleRatio = 1.0f,
                        impulseSpikeFrameCount = 0,
                        recommendedParameters = currentParams,
                        deltaHash = "",
                        summary = "Calibration aborted: AudioRecordingConfiguration reports client silenced."
                    )
                }
            }

            val frames = ArrayList<ShortArray>(SUB_FRAME_COUNT)
            for (frameIdx in 0 until SUB_FRAME_COUNT) {
                if (isVoicePipelineBusy()) {
                    return@withContext CalibrationAnalysisResult(
                        status = CalibrationStatus.CALIBRATION_ABORTED_MIC_BUSY,
                        measuredFloorDbfs = -96.0f,
                        medianSubFrameDbfs = -96.0f,
                        p75SubFrameDbfs = -96.0f,
                        zeroSampleRatio = 0f,
                        impulseSpikeFrameCount = 0,
                        recommendedParameters = currentParams,
                        deltaHash = "",
                        summary = "Calibration yielded mid-sample to foreground voice request."
                    )
                }
                val chunk = ShortArray(SAMPLES_PER_SUB_FRAME_16KHZ)
                var readTotal = 0
                while (readTotal < SAMPLES_PER_SUB_FRAME_16KHZ) {
                    val read = recorder.read(chunk, readTotal, SAMPLES_PER_SUB_FRAME_16KHZ - readTotal)
                    if (read <= 0) break
                    readTotal += read
                }
                if (readTotal > 0) {
                    frames.add(if (readTotal == chunk.size) chunk else chunk.copyOf(readTotal))
                }
            }

            val blacklistedSet = envelope.blacklistedDeltas.map { it.deltaHash }.toSet()
            analyzeThirtySubFramesPcm16(
                frames = frames,
                currentParams = currentParams,
                roomIntent = envelope.roomAcousticsIntent,
                blacklistedHashes = blacklistedSet
            )
        } catch (t: Throwable) {
            CalibrationAnalysisResult(
                status = CalibrationStatus.CALIBRATION_ABORTED_MIC_BUSY,
                measuredFloorDbfs = -96.0f,
                medianSubFrameDbfs = -96.0f,
                p75SubFrameDbfs = -96.0f,
                zeroSampleRatio = 0f,
                impulseSpikeFrameCount = 0,
                recommendedParameters = currentParams,
                deltaHash = "",
                summary = "Calibration error: ${t.javaClass.simpleName}"
            )
        } finally {
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
            MicHardwareMutex.releaseSafely()
        }
    }
}
