package com.example.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.profile.MicHardwareMutex
import com.example.util.AppSettingsManager
import com.example.util.WakeWordDataStoreManager
import com.example.util.WakeWordEnvironmentPreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

private const val TRAINER_TAG = "WakeWordTrainerCoord"
private const val SCRATCH_ROOT_DIR = "wake_trainer_scratch"

enum class WakeWordTrainerStep {
    QUIET_BASELINE,
    TAKE_CAPTURE,
    ANALYZING,
    SUMMARY
}

data class TrainerTakeSlotState(
    val slotIndex: Int,
    val scratchWavPath: String = "",
    val clipResult: ClipCalibrationResult? = null,
    val isRecorded: Boolean = false,
    val hasQualityFailure: Boolean = false,
    val qualityFailureReason: String? = null,
    val isOutlier: Boolean = false,
    val outlierReason: String? = null
)

data class TrainerCommitPayload(
    val phrase: String,
    val normalizedPhrase: String,
    val wakeWordId: Long?,
    val chatId: Long?,
    val chatTitle: String?,
    val recommendation: CalibrationRecommendation,
    val ambientFloorDb: Float,
    val bestClipIndex: Int,
    val committedSamplePaths: List<String>
)

data class WakeWordTrainerState(
    val isOpen: Boolean = false,
    val sessionId: String = "",
    val step: WakeWordTrainerStep = WakeWordTrainerStep.QUIET_BASELINE,
    val phrase: String = "",
    val normalizedPhrase: String = "",
    val wakeWordId: Long? = null,
    val chatId: Long? = null,
    val chatTitle: String? = null,
    val entrySource: String = "",
    val previousSensitivity: Float = 0.78f,
    val isCapturing: Boolean = false,
    val capturingBaseline: Boolean = false,
    val activeTakeIndex: Int = 0,
    val captureProgress: Float = 0f,
    val captureElapsedMs: Long = 0L,
    val liveRmsDb: Float = 0f,
    val waveformHistory: List<Float> = emptyList(),
    val baselineSkipped: Boolean = false,
    val baselineProfile: AmbientNoiseProfile? = null,
    val slots: List<TrainerTakeSlotState> = (0 until WakeWordCalibrationEngine.REQUIRED_CLIP_COUNT)
        .map { TrainerTakeSlotState(slotIndex = it) },
    val recommendation: CalibrationRecommendation? = null,
    val allTakesFailed: Boolean = false,
    val outlierSlotIndex: Int? = null,
    val outlierWarningMessage: String? = null,
    val bestClipIndex: Int? = null,
    val currentlyPlayingSlot: Int? = null,
    val playbackProgress: Float = 0f,
    val micPermissionRequired: Boolean = false,
    val wasListeningBeforeTrainer: Boolean = false,
    val statusMessage: String = "",
    val errorMessage: String? = null,
    val isCommitting: Boolean = false
) {
    val completedCount: Int
        get() = slots.count { it.isRecorded }

    val hasAllThreeTakes: Boolean
        get() = completedCount == WakeWordCalibrationEngine.REQUIRED_CLIP_COUNT

    val canApplyCalibration: Boolean
        get() = hasAllThreeTakes &&
            !allTakesFailed &&
            !isCapturing &&
            !isCommitting &&
            recommendation != null
}

/**
 * Coordinates the 3-Take Wake-Word Trainer wizard across all wake-word creation and edit flows:
 * - Automatic background listener pause & safe restore
 * - Optional 2-second ambient noise check
 * - Scratch-first WAV capture (with ON_PAUSE / ON_STOP abort & cleanup)
 * - Transient media audio-focus preview playback (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`)
 * - On-device DSP sensitivity + ambient offset + best clip + 1-of-3 outlier + all-failed guards
 * - Atomic commit to permanent storage and stale `.wav` purging
 */
object WakeWordTrainerCoordinator {

    const val SAVED_STATE_KEY = "wake_word_trainer_wizard_bundle_v1"

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val _state = MutableStateFlow(WakeWordTrainerState())
    val state: StateFlow<WakeWordTrainerState> = _state.asStateFlow()

    // In-memory raw 16kHz PCM buffers keyed by slot index for instant DSP evaluation & playback
    private val slotPcmCache = HashMap<Int, ByteArray>(3)

    private var trainerRecorder: AudioRecorder? = null
    private var captureJob: Job? = null
    private var previewProgressJob: Job? = null

    // Trainer-scoped playback lease coordinator prevents SnippetAudioPlayer from re-arming passive mic while wizard is open
    private val trainerPlaybackLeaseCoordinator = object : UserPlaybackLeaseCoordinator {
        override fun acquireUserPlaybackSession(source: String): Long = 1L
        override fun releaseUserPlaybackSession(leaseToken: Long, reason: String) = Unit
    }
    private val previewPlayer: SnippetAudioPlayer by lazy {
        SnippetAudioPlayer(
            scope = scope,
            playbackLeaseCoordinator = trainerPlaybackLeaseCoordinator
        )
    }

    private var activeFocusRequest: AudioFocusRequest? = null
    private var focusAudioManager: AudioManager? = null
    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        if (focusChange == AudioManager.AUDIOFOCUS_LOSS ||
            focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
        ) {
            previewPlayer.stop()
            _state.update { it.copy(currentlyPlayingSlot = null, playbackProgress = 0f) }
        }
    }

    // Lifecycle & background listener hooks bound by MainActivity / MainViewModel
    private var snapshotIsListeningHook: (() -> Boolean)? = null
    private var pauseBackgroundListenerHook: (() -> Unit)? = null
    private var resumeBackgroundListenerHook: (() -> Unit)? = null
    private var onCommittedHook: ((TrainerCommitPayload) -> Unit)? = null

    /**
     * Test/runtime hook to inspect or override captured PCM buffers during deterministic unit/UI tests.
     */
    @Volatile
    internal var syntheticQuietPcmForTest: ByteArray? = null

    @Volatile
    internal var syntheticTakePcmForTest: ((slotIndex: Int) -> ByteArray)? = null

    @Volatile
    internal var lastRequestedAudioFocusTypeForTest: Int? = null

    @Volatile
    internal var lastRequestedAudioUsageForTest: Int? = null

    @Volatile
    internal var audioFocusAbandonedCountForTest: Int = 0

    fun bindHostCallbacks(
        isBackgroundListeningActive: () -> Boolean,
        pauseBackgroundListener: () -> Unit,
        resumeBackgroundListener: () -> Unit,
        onCalibrationCommitted: (TrainerCommitPayload) -> Unit
    ) {
        snapshotIsListeningHook = isBackgroundListeningActive
        pauseBackgroundListenerHook = pauseBackgroundListener
        resumeBackgroundListenerHook = resumeBackgroundListener
        onCommittedHook = onCalibrationCommitted
    }

    /**
     * Launches the Wake-Word Trainer wizard when [previousPhrase] and [candidatePhrase]
     * differ semantically after normalization (ignoring casing/whitespace-only tweaks).
     * Returns true if the trainer was opened.
     */
    fun openTrainerIfPhraseChanged(
        context: Context,
        previousPhrase: String?,
        candidatePhrase: String,
        wakeWordId: Long? = null,
        chatId: Long? = null,
        chatTitle: String? = null,
        previousSensitivity: Float = AppSettingsManager.getWakeWordSensitivityThreshold(context),
        entrySource: String
    ): Boolean {
        val cleaned = WakePhraseValidationEngine.cleanDisplayPhrase(candidatePhrase)
        if (!WakePhraseValidationEngine.isValidSpeechPhrase(cleaned)) {
            return false
        }
        val normPrev = previousPhrase?.let { WakePhraseValidationEngine.normalizePhrase(it) }
            ?.takeIf { it.isNotEmpty() }
        val normNext = WakePhraseValidationEngine.normalizePhrase(cleaned)
        if (normPrev != null && normPrev == normNext) {
            return false
        }
        openTrainer(
            context = context,
            phrase = cleaned,
            wakeWordId = wakeWordId,
            chatId = chatId,
            chatTitle = chatTitle,
            previousSensitivity = previousSensitivity,
            entrySource = entrySource
        )
        return true
    }

    /**
     * Explicitly opens (or re-opens) the 3-Take Wake-Word Trainer wizard for [phrase].
     */
    fun openTrainer(
        context: Context,
        phrase: String,
        wakeWordId: Long? = null,
        chatId: Long? = null,
        chatTitle: String? = null,
        previousSensitivity: Float = AppSettingsManager.getWakeWordSensitivityThreshold(context),
        entrySource: String = "manual"
    ) {
        val appContext = context.applicationContext ?: context
        val cleanPhrase = WakePhraseValidationEngine.cleanDisplayPhrase(phrase).ifBlank { "Hey Gemini" }
        val normPhrase = WakePhraseValidationEngine.normalizePhrase(cleanPhrase)

        // Purge any orphaned scratch session before starting cleanly
        abortActiveCaptureInternal(appContext, deleteActivePartialFile = true)
        stopTakePreview(appContext)
        purgeAllScratchDirectories(appContext)
        slotPcmCache.clear()

        val wasListening = runCatching { snapshotIsListeningHook?.invoke() == true }.getOrDefault(false)
        if (wasListening) {
            runCatching { pauseBackgroundListenerHook?.invoke() }
        }

        val sessionId = UUID.randomUUID().toString().take(12)
        val hasMicPerm = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        _state.value = WakeWordTrainerState(
            isOpen = true,
            sessionId = sessionId,
            step = WakeWordTrainerStep.QUIET_BASELINE,
            phrase = cleanPhrase,
            normalizedPhrase = normPhrase,
            wakeWordId = wakeWordId?.takeIf { it > 0L },
            chatId = chatId?.takeIf { it > 0L },
            chatTitle = chatTitle?.trim()?.takeIf { it.isNotBlank() },
            entrySource = entrySource,
            previousSensitivity = previousSensitivity.coerceIn(0.50f, 0.98f),
            micPermissionRequired = !hasMicPerm,
            wasListeningBeforeTrainer = wasListening,
            statusMessage = if (hasMicPerm) {
                "Optional 2-second quiet room check, or jump right into 3 spoken takes."
            } else {
                "Microphone permission needed to record your 3 wake-word takes."
            }
        )
    }

    fun onMicPermissionResult(context: Context, granted: Boolean) {
        val appContext = context.applicationContext ?: context
        _state.update {
            it.copy(
                micPermissionRequired = !granted,
                errorMessage = if (granted) null else "Microphone permission denied. Tap Skip to keep your default sensitivity.",
                statusMessage = if (granted) {
                    "Microphone ready — check room noise or record Take 1."
                } else {
                    it.statusMessage
                }
            )
        }
        if (!granted && _state.value.wasListeningBeforeTrainer) {
            // Keep paused until user skips or grants permission
            runCatching { WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("trainer_perm_denied") }
        }
    }

    fun skipBaselineToTakes(context: Context) {
        val appContext = context.applicationContext ?: context
        abortActiveCaptureInternal(appContext, deleteActivePartialFile = true)
        val defaultBaseline = AmbientNoiseProfile(
            meanNoiseDb = 22f,
            peakNoiseDb = 28f,
            noiseZcr = 0.08f,
            sampleDurationMs = 0L,
            classification = AmbientNoiseClassification.QUIET,
            isInterfering = false,
            diagnosticHint = "Skipped quiet room check — using clean-room baseline (22 dB)."
        )
        _state.update {
            it.copy(
                step = WakeWordTrainerStep.TAKE_CAPTURE,
                baselineSkipped = true,
                baselineProfile = defaultBaseline,
                activeTakeIndex = nextIncompleteSlotIndex(it.slots),
                isCapturing = false,
                capturingBaseline = false,
                captureProgress = 0f,
                captureElapsedMs = 0L,
                liveRmsDb = 0f,
                waveformHistory = emptyList(),
                errorMessage = null,
                statusMessage = "Say \"${it.phrase}\" naturally into your microphone (Take 1 of 3)."
            )
        }
    }

    fun startQuietBaselineCapture(context: Context) {
        val appContext = context.applicationContext ?: context
        val current = _state.value
        if (!current.isOpen || current.isCapturing) return

        val testPcm = syntheticQuietPcmForTest
        if (testPcm == null && !hasMicPermission(appContext)) {
            _state.update {
                it.copy(
                    micPermissionRequired = true,
                    errorMessage = "Grant Microphone permission to sample room noise, or tap Skip Check."
                )
            }
            return
        }

        stopTakePreview(appContext)
        pauseBackgroundMicIfNeeded()

        if (testPcm != null) {
            val profile = WakeWordCalibrationEngine.analyzeAmbientBaseline(testPcm)
            _state.update {
                it.copy(
                    step = WakeWordTrainerStep.TAKE_CAPTURE,
                    baselineSkipped = false,
                    baselineProfile = profile,
                    activeTakeIndex = nextIncompleteSlotIndex(it.slots),
                    isCapturing = false,
                    capturingBaseline = false,
                    captureProgress = 1f,
                    errorMessage = null,
                    statusMessage = "${profile.classification.displayLabel} (${profile.meanNoiseDb.toInt()} dB). Now record Take 1 of 3."
                )
            }
            return
        }

        if (!MicHardwareMutex.tryAcquire()) {
            _state.update {
                it.copy(errorMessage = "Microphone is busy resetting. Please wait a moment and try again.")
            }
            return
        }

        val scratchDir = ensureSessionScratchDir(appContext, current.sessionId)
        val baselineFile = File(scratchDir, "quiet_baseline.wav")
        val recorder = obtainRecorder(appContext)
        recorder.setIntentionallyPaused(false)
        val startResult = recorder.start(baselineFile)
        if (startResult.isFailure) {
            MicHardwareMutex.releaseSafely()
            _state.update {
                it.copy(
                    errorMessage = "Could not open microphone (${startResult.exceptionOrNull()?.message ?: "hardware busy"})."
                )
            }
            return
        }

        _state.update {
            it.copy(
                step = WakeWordTrainerStep.QUIET_BASELINE,
                isCapturing = true,
                capturingBaseline = true,
                captureProgress = 0f,
                captureElapsedMs = 0L,
                liveRmsDb = 0f,
                waveformHistory = emptyList(),
                errorMessage = null,
                statusMessage = "Stay quiet for 2 seconds while sampling room acoustics…"
            )
        }

        captureJob?.cancel()
        captureJob = scope.launch {
            val targetMs = WakeWordCalibrationEngine.QUIET_CHECK_DURATION_MS
            val startedAt = System.currentTimeMillis()
            try {
                while (isActive && _state.value.isCapturing && _state.value.capturingBaseline) {
                    val elapsed = System.currentTimeMillis() - startedAt
                    val progress = (elapsed.toFloat() / targetMs.toFloat()).coerceIn(0f, 1f)
                    val rms = recorder.lastChunkRmsDb
                    _state.update { st ->
                        st.copy(
                            captureProgress = progress,
                            captureElapsedMs = elapsed,
                            liveRmsDb = rms,
                            waveformHistory = (st.waveformHistory + rms).takeLast(28)
                        )
                    }
                    if (elapsed >= targetMs) {
                        break
                    }
                    delay(45L)
                }
            } finally {
                if (_state.value.isOpen && _state.value.capturingBaseline) {
                    finalizeQuietBaselineCapture(appContext, baselineFile)
                }
            }
        }
    }

    private fun finalizeQuietBaselineCapture(context: Context, baselineFile: File) {
        val recorder = trainerRecorder
        val pcmBytes = recorder?.lastRecordedPcmBytes ?: ByteArray(0)
        runCatching { recorder?.stop() }
        runCatching { recorder?.stopAndReleaseHardware() }
        MicHardwareMutex.releaseSafely()
        runCatching { baselineFile.delete() }

        val effectivePcm = if (pcmBytes.isNotEmpty()) pcmBytes else ByteArray(3200)
        val profile = WakeWordCalibrationEngine.analyzeAmbientBaseline(effectivePcm)
        _state.update {
            it.copy(
                step = WakeWordTrainerStep.TAKE_CAPTURE,
                baselineSkipped = false,
                baselineProfile = profile,
                activeTakeIndex = nextIncompleteSlotIndex(it.slots),
                isCapturing = false,
                capturingBaseline = false,
                captureProgress = 0f,
                captureElapsedMs = 0L,
                liveRmsDb = 0f,
                waveformHistory = emptyList(),
                errorMessage = null,
                statusMessage = "${profile.classification.displayLabel} (${profile.meanNoiseDb.toInt()} dB). Record Take 1 of 3."
            )
        }
    }

    fun startTakeCapture(context: Context, slotIndex: Int) {
        val appContext = context.applicationContext ?: context
        val safeSlot = slotIndex.coerceIn(0, WakeWordCalibrationEngine.REQUIRED_CLIP_COUNT - 1)
        val current = _state.value
        if (!current.isOpen || current.isCapturing) return

        val syntheticProvider = syntheticTakePcmForTest
        if (syntheticProvider == null && !hasMicPermission(appContext)) {
            _state.update {
                it.copy(
                    micPermissionRequired = true,
                    errorMessage = "Grant Microphone permission to record Take #${safeSlot + 1}."
                )
            }
            return
        }

        // Edge Case #4: Stop preview playback & abandon audio focus before opening AudioRecord
        stopTakePreview(appContext)
        pauseBackgroundMicIfNeeded()

        val scratchDir = ensureSessionScratchDir(appContext, current.sessionId)
        val scratchWavFile = File(scratchDir, "take_${safeSlot}.wav")

        if (syntheticProvider != null) {
            val pcm = syntheticProvider(safeSlot)
            val wavBytes = WakeWordManager.buildWavFromPcmBytes(pcm, WakeWordCalibrationEngine.DEFAULT_SAMPLE_RATE_HZ)
            runCatching { scratchWavFile.outputStream().use { it.write(wavBytes) } }
            completeTakeWithBuffer(
                context = appContext,
                slotIndex = safeSlot,
                scratchWavFile = scratchWavFile,
                rawOrWavBytes = wavBytes
            )
            return
        }

        if (!MicHardwareMutex.tryAcquire()) {
            _state.update {
                it.copy(errorMessage = "Microphone is busy — pause other audio and tap Record Take #${safeSlot + 1}.")
            }
            return
        }

        val recorder = obtainRecorder(appContext)
        recorder.setIntentionallyPaused(false)
        val started = recorder.start(scratchWavFile)
        if (started.isFailure) {
            MicHardwareMutex.releaseSafely()
            _state.update {
                it.copy(
                    errorMessage = "Could not start recording (${started.exceptionOrNull()?.message ?: "mic unavailable"})."
                )
            }
            return
        }

        _state.update {
            it.copy(
                step = WakeWordTrainerStep.TAKE_CAPTURE,
                activeTakeIndex = safeSlot,
                isCapturing = true,
                capturingBaseline = false,
                captureProgress = 0f,
                captureElapsedMs = 0L,
                liveRmsDb = 0f,
                waveformHistory = emptyList(),
                errorMessage = null,
                statusMessage = "Speak \"${it.phrase}\" clearly now (Take ${safeSlot + 1} of 3)…"
            )
        }

        captureJob?.cancel()
        captureJob = scope.launch {
            val maxMs = WakeWordCalibrationEngine.CLIP_MAX_DURATION_MS
            val startedAt = System.currentTimeMillis()
            try {
                while (isActive && _state.value.isCapturing && !_state.value.capturingBaseline) {
                    val elapsed = System.currentTimeMillis() - startedAt
                    val progress = (elapsed.toFloat() / maxMs.toFloat()).coerceIn(0f, 1f)
                    val rms = recorder.lastChunkRmsDb
                    _state.update { st ->
                        st.copy(
                            captureProgress = progress,
                            captureElapsedMs = elapsed,
                            liveRmsDb = rms,
                            waveformHistory = (st.waveformHistory + rms).takeLast(32)
                        )
                    }
                    if (elapsed >= maxMs) {
                        break
                    }
                    delay(45L)
                }
            } finally {
                if (_state.value.isOpen && _state.value.isCapturing && !_state.value.capturingBaseline) {
                    stopTakeCapture(appContext)
                }
            }
        }
    }

    fun stopTakeCapture(context: Context) {
        val appContext = context.applicationContext ?: context
        val current = _state.value
        if (!current.isOpen || !current.isCapturing || current.capturingBaseline) return

        captureJob?.cancel()
        captureJob = null

        val slotIndex = current.activeTakeIndex.coerceIn(0, 2)
        val scratchDir = ensureSessionScratchDir(appContext, current.sessionId)
        val scratchWavFile = File(scratchDir, "take_${slotIndex}.wav")

        val recorder = trainerRecorder
        val bufferedPcm = recorder?.lastRecordedPcmBytes ?: ByteArray(0)
        val stopRes = recorder?.stop()
        runCatching { recorder?.stopAndReleaseHardware() }
        MicHardwareMutex.releaseSafely()

        val resultFile = stopRes?.getOrNull() ?: scratchWavFile
        val fileBytes = if (resultFile.exists() && resultFile.length() > 44L) {
            runCatching { resultFile.readBytes() }.getOrDefault(ByteArray(0))
        } else if (bufferedPcm.isNotEmpty()) {
            val wav = WakeWordManager.buildWavFromPcmBytes(bufferedPcm, WakeWordCalibrationEngine.DEFAULT_SAMPLE_RATE_HZ)
            runCatching { scratchWavFile.outputStream().use { it.write(wav) } }
            wav
        } else {
            ByteArray(0)
        }

        completeTakeWithBuffer(
            context = appContext,
            slotIndex = slotIndex,
            scratchWavFile = scratchWavFile,
            rawOrWavBytes = fileBytes
        )
    }

    private fun completeTakeWithBuffer(
        context: Context,
        slotIndex: Int,
        scratchWavFile: File,
        rawOrWavBytes: ByteArray
    ) {
        val current = _state.value
        val baseline = current.baselineProfile ?: AmbientNoiseProfile(
            meanNoiseDb = 22f,
            peakNoiseDb = 28f,
            noiseZcr = 0.08f,
            sampleDurationMs = 0L,
            classification = AmbientNoiseClassification.QUIET,
            isInterfering = false,
            diagnosticHint = "Clean-room baseline assumed."
        )

        val rawPcm = WakeWordManager.extractPcmFromWavOrRaw(rawOrWavBytes)
        slotPcmCache[slotIndex] = rawPcm

        val clipAnalysis = WakeWordCalibrationEngine.analyzeWakeWordClip(
            slotIndex = slotIndex,
            phrase = current.phrase,
            pcmBytes = rawPcm,
            baseline = baseline,
            wavFilePath = scratchWavFile.absolutePath,
            sampleRateHz = WakeWordCalibrationEngine.DEFAULT_SAMPLE_RATE_HZ
        )

        val updatedSlots = current.slots.map { slot ->
            if (slot.slotIndex == slotIndex) {
                slot.copy(
                    scratchWavPath = scratchWavFile.absolutePath,
                    clipResult = clipAnalysis,
                    isRecorded = true,
                    hasQualityFailure = clipAnalysis.hasQualityFailure,
                    qualityFailureReason = clipAnalysis.qualityFailureReason,
                    isOutlier = false,
                    outlierReason = null
                )
            } else {
                slot
            }
        }

        recomputeCalibrationFromSlots(
            baseState = current.copy(
                baselineProfile = baseline,
                slots = updatedSlots,
                isCapturing = false,
                capturingBaseline = false,
                captureProgress = 0f,
                captureElapsedMs = 0L,
                liveRmsDb = 0f,
                waveformHistory = emptyList()
            ),
            advanceToNextIncomplete = true
        )
    }

    fun selectSlotForRetake(slotIndex: Int) {
        val safe = slotIndex.coerceIn(0, 2)
        _state.update { st ->
            if (st.isCapturing) return@update st
            st.copy(
                step = WakeWordTrainerStep.TAKE_CAPTURE,
                activeTakeIndex = safe,
                errorMessage = null,
                statusMessage = "Ready to re-record Take #${safe + 1} for \"${st.phrase}\"."
            )
        }
    }

    fun navigateToSummaryIfReady() {
        _state.update { st ->
            if (!st.hasAllThreeTakes || st.isCapturing) return@update st
            st.copy(step = WakeWordTrainerStep.SUMMARY)
        }
    }

    private fun recomputeCalibrationFromSlots(
        baseState: WakeWordTrainerState,
        advanceToNextIncomplete: Boolean
    ) {
        val baseline = baseState.baselineProfile ?: AmbientNoiseProfile(
            meanNoiseDb = 22f,
            peakNoiseDb = 28f,
            noiseZcr = 0.08f,
            sampleDurationMs = 0L,
            classification = AmbientNoiseClassification.QUIET,
            isInterfering = false,
            diagnosticHint = "Clean-room baseline assumed."
        )

        val recordedSlots = baseState.slots.filter { it.isRecorded && it.clipResult != null }
        val recordedClips = recordedSlots.mapNotNull { it.clipResult }
        val recordedBuffers = recordedSlots.map { slotPcmCache[it.slotIndex] ?: ByteArray(0) }

        val allRecorded = recordedSlots.size == WakeWordCalibrationEngine.REQUIRED_CLIP_COUNT
        val allFailed = allRecorded && recordedSlots.all { it.hasQualityFailure }

        // Edge Case #5: 1-of-3 Acoustic Outlier Guard
        val outlierResult = if (allRecorded && !allFailed) {
            WakeWordCalibrationEngine.detectAcousticOutlierSlot(
                clips = recordedClips,
                clipPcmBuffers = recordedBuffers
            )
        } else {
            OutlierDetectionResult()
        }

        val flaggedSlots = baseState.slots.map { slot ->
            val isOutlier = outlierResult.outlierSlotIndex == slot.slotIndex
            val outlierReason = if (isOutlier) outlierResult.reason else null
            slot.copy(
                isOutlier = isOutlier,
                outlierReason = outlierReason,
                clipResult = slot.clipResult?.copy(isOutlier = isOutlier, outlierReason = outlierReason)
            )
        }

        val finalClips = flaggedSlots.mapNotNull { it.clipResult }
        val recommendation = if (allRecorded) {
            WakeWordCalibrationEngine.computeRecommendation(
                phrase = baseState.phrase,
                baseline = baseline,
                clips = finalClips,
                clipPcmBuffers = flaggedSlots.map { slotPcmCache[it.slotIndex] ?: ByteArray(0) }
            )
        } else {
            null
        }

        val bestClipIdx = if (allRecorded && !allFailed) {
            finalClips
                .filterNot { it.hasQualityFailure }
                .maxByOrNull { it.clipConfidence }
                ?.slotIndex
                ?: finalClips.maxByOrNull { it.clipConfidence }?.slotIndex
        } else {
            null
        }

        val nextStep = if (allRecorded) {
            WakeWordTrainerStep.SUMMARY
        } else {
            WakeWordTrainerStep.TAKE_CAPTURE
        }
        val nextSlot = if (advanceToNextIncomplete) {
            nextIncompleteSlotIndex(flaggedSlots)
        } else {
            baseState.activeTakeIndex
        }

        val statusMsg = when {
            allFailed ->
                "All 3 takes failed quality checks. Retake flagged slots or tap Skip to keep default sensitivity."
            allRecorded && outlierResult.outlierSlotIndex != null ->
                outlierResult.reason ?: "Take #${outlierResult.outlierSlotIndex + 1} stands out from your other two takes."
            allRecorded ->
                "Calibration ready: ${(recommendation?.recommendedSensitivity?.times(100)?.toInt() ?: 78)}% sensitivity & +${recommendation?.recommendedAmbientOffsetDb?.toInt() ?: 0} dB noise offset."
            else ->
                "Take recorded (${recordedSlots.size}/3). Record Take ${nextSlot + 1} of 3."
        }

        _state.value = baseState.copy(
            step = nextStep,
            activeTakeIndex = nextSlot,
            slots = flaggedSlots,
            recommendation = recommendation,
            allTakesFailed = allFailed,
            outlierSlotIndex = outlierResult.outlierSlotIndex,
            outlierWarningMessage = outlierResult.reason,
            bestClipIndex = bestClipIdx,
            statusMessage = statusMsg,
            errorMessage = if (allFailed) {
                "All 3 takes had severe clipping, silent audio, or duration under 250 ms. Please retake or tap Skip."
            } else {
                null
            }
        )
    }

    /**
     * Edge Case #4: Audio Focus & Preview Playback Contention Guard.
     * Ensures active AudioRecord capture is completely stopped, acquires
     * AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK with USAGE_MEDIA / CONTENT_TYPE_SPEECH
     * for clean speaker playback on earpiece-less tablets/handhelds, and releases
     * focus cleanly when finished or stopped.
     */
    fun playTakePreview(context: Context, slotIndex: Int) {
        val appContext = context.applicationContext ?: context
        val safe = slotIndex.coerceIn(0, 2)
        val current = _state.value

        if (current.currentlyPlayingSlot == safe) {
            stopTakePreview(appContext)
            return
        }

        // Stop active capture strictly before playing audio
        if (current.isCapturing) {
            abortActiveCaptureInternal(appContext, deleteActivePartialFile = true)
        } else {
            runCatching { trainerRecorder?.stopAndReleaseHardware() }
            MicHardwareMutex.releaseSafely()
        }

        val slot = current.slots.getOrNull(safe) ?: return
        val wavFile = slot.scratchWavPath.takeIf { it.isNotBlank() }?.let { File(it) }
        val pcmBytes = slotPcmCache[safe]?.takeIf { it.isNotEmpty() }
            ?: wavFile?.takeIf { it.exists() && it.length() > 44L }
                ?.let { runCatching { WakeWordManager.extractPcmFromWavOrRaw(it.readBytes()) }.getOrNull() }

        if ((wavFile == null || !wavFile.exists() || wavFile.length() <= 44L) && (pcmBytes == null || pcmBytes.isEmpty())) {
            _state.update { it.copy(errorMessage = "No recorded audio found for Take #${safe + 1}.") }
            return
        }

        requestTransientPreviewAudioFocus(appContext)

        _state.update {
            it.copy(
                currentlyPlayingSlot = safe,
                playbackProgress = 0f,
                errorMessage = null
            )
        }

        val onFinish: () -> Unit = {
            abandonPreviewAudioFocus()
            previewProgressJob?.cancel()
            _state.update { st ->
                if (st.currentlyPlayingSlot == safe) {
                    st.copy(currentlyPlayingSlot = null, playbackProgress = 0f)
                } else {
                    st
                }
            }
        }

        if (wavFile != null && wavFile.exists() && wavFile.length() > 44L) {
            previewPlayer.play(wavFile, onComplete = onFinish)
        } else if (pcmBytes != null) {
            previewPlayer.playPcmOrWavBytes(
                bytes = pcmBytes,
                sampleRate = WakeWordCalibrationEngine.DEFAULT_SAMPLE_RATE_HZ,
                label = "trainer_preview_take_$safe",
                onComplete = onFinish
            )
        }

        previewProgressJob?.cancel()
        previewProgressJob = scope.launch {
            while (isActive && _state.value.currentlyPlayingSlot == safe) {
                _state.update { st ->
                    st.copy(playbackProgress = previewPlayer.playbackProgress.value)
                }
                delay(45L)
            }
        }
    }

    fun stopTakePreview(context: Context) {
        previewProgressJob?.cancel()
        previewProgressJob = null
        runCatching { previewPlayer.stop() }
        abandonPreviewAudioFocus()
        _state.update { it.copy(currentlyPlayingSlot = null, playbackProgress = 0f) }
    }

    private fun requestTransientPreviewAudioFocus(context: Context) {
        val am = (context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager) ?: return
        focusAudioManager = am
        lastRequestedAudioFocusTypeForTest = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        lastRequestedAudioUsageForTest = AudioAttributes.USAGE_MEDIA
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
            activeFocusRequest = req
            runCatching { am.requestAudioFocus(req) }
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                am.requestAudioFocus(
                    focusChangeListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        }
    }

    private fun abandonPreviewAudioFocus() {
        val am = focusAudioManager ?: return
        val req = activeFocusRequest
        activeFocusRequest = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && req != null) {
            runCatching { am.abandonAudioFocusRequest(req) }
        } else {
            @Suppress("DEPRECATION")
            runCatching { am.abandonAudioFocus(focusChangeListener) }
        }
        audioFocusAbandonedCountForTest++
    }

    /**
     * Edge Case #3: Rotation, Process Death & Lifecycle Cleanup Guard.
     * On ON_PAUSE / ON_STOP: aborts any in-progress capture, cleans up partial scratch buffer,
     * releases MicHardwareMutex, abandons preview audio focus, and restores prior passive listening
     * while preserving completed take slots.
     */
    fun onLifecyclePauseOrStop(context: Context, reason: String = "lifecycle_pause_stop") {
        val appContext = context.applicationContext ?: context
        val current = _state.value
        if (!current.isOpen) return

        val wasCapturingNow = current.isCapturing
        if (wasCapturingNow) {
            abortActiveCaptureInternal(appContext, deleteActivePartialFile = true)
            _state.update { st ->
                st.copy(
                    isCapturing = false,
                    capturingBaseline = false,
                    captureProgress = 0f,
                    captureElapsedMs = 0L,
                    liveRmsDb = 0f,
                    waveformHistory = emptyList(),
                    statusMessage = "Recording paused when app moved to background — tap to record again."
                )
            }
        }
        stopTakePreview(appContext)
        if (current.wasListeningBeforeTrainer && reason != "config_change_preserve") {
            runCatching { resumeBackgroundListenerHook?.invoke() }
        }
    }

    /**
     * Edge Case #6: Atomic Commit & Orphaned Audio Cleanup.
     * Promotes the 3 scratch takes into permanent WakeWordStorageManager WAV files ONLY when
     * calibration is valid (`!allTakesFailed && hasAllThreeTakes`), purges stale files, persists
     * sensitivity + ambient offset + preset + best template, deletes scratch directory, and restores mic.
     */
    fun applyAndCommitCalibration(
        context: Context,
        onComplete: ((TrainerCommitPayload) -> Unit)? = null
    ) {
        val appContext = context.applicationContext ?: context
        val current = _state.value
        val recommendation = current.recommendation
        if (!current.canApplyCalibration || recommendation == null) {
            _state.update {
                it.copy(
                    errorMessage = if (current.allTakesFailed) {
                        "Cannot apply failed takes. Retake flagged takes or tap Skip."
                    } else {
                        "Complete all 3 takes before applying calibration."
                    }
                )
            }
            return
        }

        stopTakePreview(appContext)
        _state.update { it.copy(isCommitting = true, errorMessage = null) }

        scope.launch {
            val committedPayload = withContext(Dispatchers.IO) {
                val storageManager = WakeWordStorageManager(appContext)
                val chatId = current.chatId?.takeIf { it > 0L }
                val slug = current.normalizedPhrase.replace(Regex("[^a-z0-9]+"), "_").ifBlank { "custom" }

                // Purge stale phrase-scoped WAV/PCM files if overwriting an older phrase calibration
                purgeStalePermanentSamplesForTarget(storageManager, chatId, slug)

                val permanentPaths = ArrayList<String>(WakeWordCalibrationEngine.REQUIRED_CLIP_COUNT)
                for (slotIndex in 0 until WakeWordCalibrationEngine.REQUIRED_CLIP_COUNT) {
                    val slot = current.slots.getOrNull(slotIndex) ?: continue
                    val targetFile = if (chatId != null) {
                        storageManager.getSnippetFile(chatId, slotIndex)
                    } else {
                        File(storageManager.storageDir, "wake_phrase_${slug}_$slotIndex.wav")
                    }
                    targetFile.parentFile?.mkdirs()

                    val tempStageFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
                    val scratchFile = slot.scratchWavPath.takeIf { it.isNotBlank() }?.let { File(it) }
                    val pcmBytes = slotPcmCache[slotIndex]
                    val bytesToWrite = when {
                        scratchFile != null && scratchFile.exists() && scratchFile.length() > 44L ->
                            scratchFile.readBytes()
                        pcmBytes != null && pcmBytes.isNotEmpty() ->
                            WakeWordManager.buildWavFromPcmBytes(
                                pcmBytes,
                                WakeWordCalibrationEngine.DEFAULT_SAMPLE_RATE_HZ
                            )
                        else -> ByteArray(0)
                    }

                    if (bytesToWrite.isNotEmpty()) {
                        tempStageFile.outputStream().use { it.write(bytesToWrite) }
                        if (targetFile.exists()) {
                            targetFile.delete()
                        }
                        if (!tempStageFile.renameTo(targetFile)) {
                            tempStageFile.copyTo(targetFile, overwrite = true)
                            tempStageFile.delete()
                        }
                        permanentPaths.add(targetFile.absolutePath)
                    }
                }

                // Register best acoustic template & persist global/per-phrase settings
                val bestIdx = (current.bestClipIndex ?: 0).coerceIn(0, 2)
                val appliedRecommendation = recommendation.copy(applied = true)
                AppSettingsManager.setWakeWordSensitivityThreshold(
                    appContext,
                    appliedRecommendation.recommendedSensitivity
                )
                AppSettingsManager.setAmbientNoiseFloorOffsetDb(
                    appContext,
                    appliedRecommendation.recommendedAmbientOffsetDb
                )
                AppSettingsManager.setManualVadOffsetEnabled(
                    appContext,
                    appliedRecommendation.recommendedAmbientOffsetDb > 0f
                )
                AppSettingsManager.setWakeWordEnvironmentPreset(
                    appContext,
                    appliedRecommendation.recommendedEnvironmentPreset
                )
                if (appliedRecommendation.bestTemplateBytes.isNotEmpty()) {
                    LocalKeywordSpotterEngine.registerCustomWakeWordTemplate(
                        wakePhrase = current.phrase,
                        pcmBytes = appliedRecommendation.bestTemplateBytes
                    )
                }
                LocalKeywordSpotterEngine.syncConfiguration(
                    customWakePhrase = current.phrase,
                    sensitivityThreshold = appliedRecommendation.recommendedSensitivity,
                    targetChatId = chatId,
                    targetChatTitle = current.chatTitle
                )

                val floorDb = current.baselineProfile?.meanNoiseDb ?: 22f
                WakeWordDataStoreManager.saveTrainedWakeWordCalibrationMeta(
                    context = appContext,
                    meta = WakeWordDataStoreManager.TrainedWakeWordCalibrationMeta(
                        phrase = current.phrase,
                        normalizedPhrase = current.normalizedPhrase,
                        recommendedSensitivity = appliedRecommendation.recommendedSensitivity,
                        ambientFloorDb = floorDb,
                        ambientNoiseOffsetDb = appliedRecommendation.recommendedAmbientOffsetDb,
                        environmentPresetName = appliedRecommendation.recommendedEnvironmentPreset.name,
                        bestClipIndex = bestIdx,
                        overallConfidence = appliedRecommendation.overallConfidence,
                        averageSnrDb = appliedRecommendation.averageSnrDb,
                        trainedAtEpochMs = System.currentTimeMillis()
                    )
                )

                // Clean scratch folder completely once committed
                purgeAllScratchDirectories(appContext)
                slotPcmCache.clear()

                TrainerCommitPayload(
                    phrase = current.phrase,
                    normalizedPhrase = current.normalizedPhrase,
                    wakeWordId = current.wakeWordId,
                    chatId = chatId,
                    chatTitle = current.chatTitle,
                    recommendation = appliedRecommendation,
                    ambientFloorDb = floorDb,
                    bestClipIndex = bestIdx,
                    committedSamplePaths = permanentPaths
                )
            }

            runCatching { onCommittedHook?.invoke(committedPayload) }
            runCatching { onComplete?.invoke(committedPayload) }

            val shouldResume = current.wasListeningBeforeTrainer
            _state.value = WakeWordTrainerState()
            if (shouldResume) {
                runCatching { resumeBackgroundListenerHook?.invoke() }
            }
        }
    }

    /**
     * Cancels or skips training without modifying existing sensitivity or leaving orphaned `.wav` scratch files.
     */
    fun skipOrCancelTrainer(context: Context) {
        val appContext = context.applicationContext ?: context
        val wasListening = _state.value.wasListeningBeforeTrainer
        abortActiveCaptureInternal(appContext, deleteActivePartialFile = true)
        stopTakePreview(appContext)
        purgeAllScratchDirectories(appContext)
        slotPcmCache.clear()
        _state.value = WakeWordTrainerState()
        if (wasListening) {
            runCatching { resumeBackgroundListenerHook?.invoke() }
        }
    }

    fun exportToSavedBundle(): Bundle {
        val s = _state.value
        return Bundle().apply {
            putBoolean("isOpen", s.isOpen)
            putString("sessionId", s.sessionId)
            putString("step", s.step.name)
            putString("phrase", s.phrase)
            putString("normalizedPhrase", s.normalizedPhrase)
            putLong("wakeWordId", s.wakeWordId ?: -1L)
            putLong("chatId", s.chatId ?: -1L)
            putString("chatTitle", s.chatTitle.orEmpty())
            putString("entrySource", s.entrySource)
            putFloat("previousSensitivity", s.previousSensitivity)
            putInt("activeTakeIndex", s.activeTakeIndex)
            putBoolean("baselineSkipped", s.baselineSkipped)
            putBoolean("wasListeningBeforeTrainer", s.wasListeningBeforeTrainer)
            s.baselineProfile?.let { bp ->
                putBoolean("hasBaseline", true)
                putFloat("bp_meanDb", bp.meanNoiseDb)
                putFloat("bp_peakDb", bp.peakNoiseDb)
                putFloat("bp_zcr", bp.noiseZcr)
                putLong("bp_durMs", bp.sampleDurationMs)
                putString("bp_class", bp.classification.name)
                putBoolean("bp_interf", bp.isInterfering)
                putString("bp_hint", bp.diagnosticHint)
            }
            s.slots.forEach { slot ->
                val p = "slot_${slot.slotIndex}_"
                putBoolean("${p}recorded", slot.isRecorded)
                putString("${p}path", slot.scratchWavPath)
                putBoolean("${p}failed", slot.hasQualityFailure)
                putString("${p}failReason", slot.qualityFailureReason.orEmpty())
            }
        }
    }

    fun restoreFromSavedBundle(context: Context, bundle: Bundle?) {
        if (bundle == null || !bundle.getBoolean("isOpen", false)) return
        if (_state.value.isOpen && _state.value.sessionId == bundle.getString("sessionId", "")) {
            return
        }
        val appContext = context.applicationContext ?: context
        val step = runCatching {
            WakeWordTrainerStep.valueOf(bundle.getString("step", WakeWordTrainerStep.QUIET_BASELINE.name))
        }.getOrDefault(WakeWordTrainerStep.QUIET_BASELINE)

        val baseline = if (bundle.getBoolean("hasBaseline", false)) {
            val cls = runCatching {
                AmbientNoiseClassification.valueOf(bundle.getString("bp_class", AmbientNoiseClassification.QUIET.name))
            }.getOrDefault(AmbientNoiseClassification.QUIET)
            AmbientNoiseProfile(
                meanNoiseDb = bundle.getFloat("bp_meanDb", 22f),
                peakNoiseDb = bundle.getFloat("bp_peakDb", 28f),
                noiseZcr = bundle.getFloat("bp_zcr", 0.08f),
                sampleDurationMs = bundle.getLong("bp_durMs", 2000L),
                classification = cls,
                isInterfering = bundle.getBoolean("bp_interf", false),
                diagnosticHint = bundle.getString("bp_hint", "")
            )
        } else null

        val restoredSlots = (0 until 3).map { idx ->
            val p = "slot_${idx}_"
            val path = bundle.getString("${p}path", "")
            val wavFile = path.takeIf { it.isNotBlank() }?.let { File(it) }
            val hasFile = wavFile != null && wavFile.exists() && wavFile.length() > 44L
            val wasRecorded = bundle.getBoolean("${p}recorded", false)
            val wasFailed = bundle.getBoolean("${p}failed", false)
            val failReason = bundle.getString("${p}failReason", "").takeIf { it.isNotBlank() }
            if (wasRecorded && hasFile && wavFile != null) {
                val rawPcm = runCatching {
                    WakeWordManager.extractPcmFromWavOrRaw(wavFile.readBytes())
                }.getOrDefault(ByteArray(0))
                slotPcmCache[idx] = rawPcm
                val bProfile = baseline ?: AmbientNoiseProfile(
                    meanNoiseDb = 22f,
                    peakNoiseDb = 28f,
                    noiseZcr = 0.08f,
                    sampleDurationMs = 0L,
                    classification = AmbientNoiseClassification.QUIET,
                    isInterfering = false,
                    diagnosticHint = "Clean baseline assumed."
                )
                val clip = WakeWordCalibrationEngine.analyzeWakeWordClip(
                    slotIndex = idx,
                    phrase = bundle.getString("phrase", "Hey Gemini"),
                    pcmBytes = rawPcm,
                    baseline = bProfile,
                    wavFilePath = wavFile.absolutePath
                )
                TrainerTakeSlotState(
                    slotIndex = idx,
                    scratchWavPath = wavFile.absolutePath,
                    clipResult = clip,
                    isRecorded = true,
                    hasQualityFailure = clip.hasQualityFailure,
                    qualityFailureReason = clip.qualityFailureReason
                )
            } else if (wasRecorded && wasFailed) {
                val bProfile = baseline ?: AmbientNoiseProfile(
                    meanNoiseDb = 22f,
                    peakNoiseDb = 28f,
                    noiseZcr = 0.08f,
                    sampleDurationMs = 0L,
                    classification = AmbientNoiseClassification.QUIET,
                    isInterfering = false,
                    diagnosticHint = "Clean baseline assumed."
                )
                val clip = WakeWordCalibrationEngine.analyzeWakeWordClip(
                    slotIndex = idx,
                    phrase = bundle.getString("phrase", "Hey Gemini"),
                    pcmBytes = ByteArray(0),
                    baseline = bProfile,
                    wavFilePath = path
                )
                TrainerTakeSlotState(
                    slotIndex = idx,
                    scratchWavPath = path,
                    clipResult = clip,
                    isRecorded = true,
                    hasQualityFailure = true,
                    qualityFailureReason = failReason ?: clip.qualityFailureReason
                )
            } else {
                TrainerTakeSlotState(slotIndex = idx)
            }
        }

        val restoredState = WakeWordTrainerState(
            isOpen = true,
            sessionId = bundle.getString("sessionId", UUID.randomUUID().toString().take(12)),
            step = if (step == WakeWordTrainerStep.QUIET_BASELINE && baseline == null) {
                WakeWordTrainerStep.QUIET_BASELINE
            } else if (restoredSlots.count { it.isRecorded } == 3) {
                WakeWordTrainerStep.SUMMARY
            } else {
                WakeWordTrainerStep.TAKE_CAPTURE
            },
            phrase = bundle.getString("phrase", "Hey Gemini"),
            normalizedPhrase = bundle.getString("normalizedPhrase", "hey gemini"),
            wakeWordId = bundle.getLong("wakeWordId", -1L).takeIf { it > 0L },
            chatId = bundle.getLong("chatId", -1L).takeIf { it > 0L },
            chatTitle = bundle.getString("chatTitle", "").takeIf { it.isNotBlank() },
            entrySource = bundle.getString("entrySource", "restored"),
            previousSensitivity = bundle.getFloat("previousSensitivity", 0.78f),
            activeTakeIndex = nextIncompleteSlotIndex(restoredSlots),
            baselineSkipped = bundle.getBoolean("baselineSkipped", false),
            baselineProfile = baseline,
            slots = restoredSlots,
            micPermissionRequired = !hasMicPermission(appContext),
            wasListeningBeforeTrainer = bundle.getBoolean("wasListeningBeforeTrainer", false)
        )
        recomputeCalibrationFromSlots(restoredState, advanceToNextIncomplete = false)
    }

    internal fun resetForTest() {
        captureJob?.cancel()
        captureJob = null
        previewProgressJob?.cancel()
        previewProgressJob = null
        runCatching { trainerRecorder?.cancel() }
        runCatching { previewPlayer.stop() }
        MicHardwareMutex.releaseSafely()
        slotPcmCache.clear()
        syntheticQuietPcmForTest = null
        syntheticTakePcmForTest = null
        lastRequestedAudioFocusTypeForTest = null
        lastRequestedAudioUsageForTest = null
        audioFocusAbandonedCountForTest = 0
        snapshotIsListeningHook = null
        pauseBackgroundListenerHook = null
        resumeBackgroundListenerHook = null
        onCommittedHook = null
        _state.value = WakeWordTrainerState()
    }

    private fun obtainRecorder(context: Context): AudioRecorder {
        return trainerRecorder ?: AudioRecorder(context).also { trainerRecorder = it }
    }

    private fun abortActiveCaptureInternal(context: Context, deleteActivePartialFile: Boolean) {
        captureJob?.cancel()
        captureJob = null
        val activeState = _state.value
        runCatching { trainerRecorder?.cancel() }
        runCatching { trainerRecorder?.stopAndReleaseHardware() }
        MicHardwareMutex.releaseSafely()
        if (deleteActivePartialFile && activeState.sessionId.isNotBlank()) {
            val dir = File(File(context.cacheDir, SCRATCH_ROOT_DIR), activeState.sessionId)
            if (activeState.capturingBaseline) {
                runCatching { File(dir, "quiet_baseline.wav").delete() }
            } else if (activeState.isCapturing) {
                val activeTakeFile = File(dir, "take_${activeState.activeTakeIndex}.wav")
                runCatching { activeTakeFile.delete() }
            }
        }
    }

    private fun pauseBackgroundMicIfNeeded() {
        runCatching { pauseBackgroundListenerHook?.invoke() }
        runCatching { WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("wake_trainer_capture") }
    }

    private fun hasMicPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureSessionScratchDir(context: Context, sessionId: String): File {
        val safeId = sessionId.ifBlank { "default_session" }
        return File(File(context.cacheDir, SCRATCH_ROOT_DIR), safeId).apply {
            if (!exists()) mkdirs()
        }
    }

    internal fun purgeAllScratchDirectories(context: Context) {
        runCatching {
            val root = File(context.cacheDir, SCRATCH_ROOT_DIR)
            if (root.exists()) {
                root.deleteRecursively()
            }
        }
    }

    private fun purgeStalePermanentSamplesForTarget(
        storageManager: WakeWordStorageManager,
        chatId: Long?,
        phraseSlug: String
    ) {
        runCatching {
            val files = storageManager.storageDir.listFiles() ?: return
            for (f in files) {
                if (!f.isFile) continue
                val name = f.name
                val matchesChatSlot = chatId != null && storageManager.parseChatId(name) == chatId
                val matchesGlobalPhrase = chatId == null && name.startsWith("wake_phrase_${phraseSlug}_")
                if (matchesChatSlot || matchesGlobalPhrase || name.endsWith(".tmp")) {
                    f.delete()
                }
            }
        }
    }

    private fun nextIncompleteSlotIndex(slots: List<TrainerTakeSlotState>): Int {
        return slots.firstOrNull { !it.isRecorded }?.slotIndex
            ?: slots.firstOrNull { it.hasQualityFailure }?.slotIndex
            ?: slots.firstOrNull { it.isOutlier }?.slotIndex
            ?: 0
    }
}
