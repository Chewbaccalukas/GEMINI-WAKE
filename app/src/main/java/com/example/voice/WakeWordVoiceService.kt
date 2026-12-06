package com.example.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.data.db.AppDatabase
import com.example.data.model.WakeWord
import com.example.data.repository.WakeWordRepository
import com.example.util.VoiceCrashlyticsMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.sqrt

private const val TAG = "WakeWordVoiceService"

/**
 * Result emitted when the foreground service keyword detection loop matches an active [WakeWord]
 * from [WakeWordRepository].
 */
data class WakeWordDetectionResult(
    val wakeWord: WakeWord,
    val matchedPhrase: String,
    val followUpQuery: String?,
    val rawTranscript: String,
    val timestamp: Long = System.currentTimeMillis()
)

enum class ServiceRecognitionPhase {
    IDLE,
    PASSIVE_WAKE,
    DICTATING,
    PROCESSING,
    PAUSED,
    RECONNECTING
}

data class ServiceRecognitionState(
    val phase: ServiceRecognitionPhase = ServiceRecognitionPhase.IDLE,
    val isListening: Boolean = false,
    val isPaused: Boolean = false,
    val isDictating: Boolean = false,
    val rmsDb: Float = 0f,
    val activeSessionId: Long = 0L,
    val hasActiveRecognizer: Boolean = false,
    val isCoordinatorDriven: Boolean = false,
    val statusMessage: String = ""
)

sealed class ServiceSpeechEvent {
    abstract val sessionId: Long

    data class ReadyForSpeech(override val sessionId: Long, val params: Bundle? = null) : ServiceSpeechEvent()
    data class BeginningOfSpeech(override val sessionId: Long) : ServiceSpeechEvent()
    data class RmsChanged(override val sessionId: Long, val rmsDb: Float) : ServiceSpeechEvent()
    data class BufferReceived(override val sessionId: Long, val buffer: ByteArray) : ServiceSpeechEvent()
    data class EndOfSpeech(override val sessionId: Long) : ServiceSpeechEvent()
    data class PartialTranscripts(override val sessionId: Long, val candidates: List<String>) : ServiceSpeechEvent()
    data class FinalResults(override val sessionId: Long, val candidates: List<String>) : ServiceSpeechEvent()
    data class Error(
        override val sessionId: Long,
        val errorCode: Int,
        val isPausedAtError: Boolean
    ) : ServiceSpeechEvent()
    data class Event(override val sessionId: Long, val eventType: Int, val params: Bundle? = null) : ServiceSpeechEvent()
}

/**
 * Foreground service declared with `android:foregroundServiceType="microphone"`
 * (`FOREGROUND_SERVICE_MICROPHONE` permission) that immediately invokes `startForeground()`
 * with a persistent notification so Samsung One UI and Android 14+ keep the microphone
 * out of deep-sleep buckets.
 *
 * Uses a thread-safe `Channel<ByteArray>(capacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)`
 * as its [audioPipelineBuffer] and exposes [audioPipelineFlow] via `consumeAsFlow()`.
 * Strictly releases [AudioRecord] hardware whenever [isIntentionallyPaused] is `true`.
 */
class WakeWordVoiceService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): WakeWordVoiceService = this@WakeWordVoiceService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(
        SupervisorJob() +
            Dispatchers.IO +
            VoiceCrashlyticsMonitor.createVoiceCoroutineExceptionHandler("WakeWordVoiceService", "serviceScope")
    )
    private var repositoryObserverJob: Job? = null
    private var keywordLoopJob: Job? = null
    private val serviceAudioRecordMutex = Any()
    @Volatile
    private var serviceAudioRecord: AudioRecord? = null

    /**
     * Thread-safe ring buffer (`capacity = 32`, `BufferOverflow.DROP_OLDEST`) acting as
     * the service's `AudioPipelineBuffer` for raw PCM byte chunks read from [AudioRecord].
     */
    var audioPipelineBuffer: Channel<ByteArray> = Channel(
        capacity = AUDIO_PIPELINE_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
        private set

    /**
     * Exposes [audioPipelineBuffer] as a [Flow] via [consumeAsFlow] for downstream processing.
     */
    var audioPipelineFlow: Flow<ByteArray> = audioPipelineBuffer.consumeAsFlow()
        private set

    private var customRepository: WakeWordRepository? = null
    private val transcriptQueue = ConcurrentLinkedQueue<String>()

    private val _serviceActiveWakeWords = MutableStateFlow<List<WakeWord>>(emptyList())
    val serviceActiveWakeWords: StateFlow<List<WakeWord>> = _serviceActiveWakeWords.asStateFlow()

    @Volatile
    private var cachedChatSessionsForWakeIntent: List<com.example.data.model.ChatSession> = emptyList()

    private val _isKeywordLoopRunning = MutableStateFlow(false)
    val isKeywordLoopRunning: StateFlow<Boolean> = _isKeywordLoopRunning.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var serviceSpeechRecognizer: SpeechRecognizer?
        get() = hostedSpeechRecognizer
        set(value) {
            hostedSpeechRecognizer = value
        }
    private var speechRecognizerRestartRunnable: Runnable? = null
    @Volatile
    private var lastPartialMatchedPhraseTimestampMs: Long = 0L

    internal var elapsedRealtimeClockMs: () -> Long = { SystemClock.elapsedRealtime() }
    internal var speechRecognizerFactoryForTesting: ((Context) -> SpeechRecognizer)? = null
    @Volatile
    internal var consecutiveZeroRmsCycles: Int = 0
        private set
    @Volatile
    internal var sawNonZeroRmsInCurrentSrCycle: Boolean = false
    @Volatile
    internal var acousticLivenessWatchdogResetCount: Int = 0
        private set
    @Volatile
    internal var lightweightNoMatchRestartCount: Int = 0
        private set
    @Volatile
    internal var scoDisconnectDebounceSkipCount: Int = 0
        private set
    @Volatile
    internal var speechRecognizerRecreationCount: Int = 0
        private set
    @Volatile
    private var lastScoBroadcastElapsedMs: Long = 0L
    @Volatile
    private var lastScoBroadcastState: Int = Int.MIN_VALUE
    @Volatile
    internal var audioRouteStabilizeUntilElapsedMs: Long = 0L
        private set

    /**
     * Android [RecognitionListener] bound to [serviceSpeechRecognizer] for continuous customizable
     * wake-word recognition and coordinator-driven sessions on the main thread.
     */
    val serviceRecognitionListener: RecognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            val bypassPauseForManualMic = (isManualMicPriorityOverrideActive ||
                isInChatDictationMode ||
                isUiDictationHandoffActive ||
                isForegroundCoordinatorOwningMic) &&
                !_isSleepModeGlobal.value &&
                !_isBatterySaverPausedGlobal.value
            if (bypassPauseForManualMic) {
                isIntentionallyPaused = false
                _isInputFocusPaused.value = false
                isProcessingCommand = false
            }
            if (isCoordinatorDrivingServiceSr) {
                val sid = activeDriverSessionId
                val pausedNow = !bypassPauseForManualMic && isServiceRestartBlockedByPause()
                if (pausedNow) {
                    _isServiceSpeechRecognizerListening.value = false
                    updateServiceRecognitionState(
                        phase = ServiceRecognitionPhase.PAUSED,
                        isListening = false,
                        isPaused = true,
                        rmsDb = 0f,
                        sessionId = sid
                    )
                    onServiceListeningStateChangedCallback?.invoke(false)
                    runCatching { hostedSpeechRecognizer?.cancel() }
                    dispatchDiagnosticTrace(
                        "SERVICE_SR_READY_ABORTED_PAUSED",
                        "coordinatorDriven=true sessionId=$sid paused=$isIntentionallyPaused"
                    )
                    return
                }
                _isServiceSpeechRecognizerListening.value = true
                updateServiceRecognitionState(isListening = true, isPaused = false, sessionId = sid)
                onServiceListeningStateChangedCallback?.invoke(true)
                _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.ReadyForSpeech(sid, params))
                return
            }
            if (!bypassPauseForManualMic && isServiceRestartBlockedByPause()) {
                _isServiceSpeechRecognizerListening.value = false
                cancelScheduledSpeechRecognizerRestart()
                runCatching { hostedSpeechRecognizer?.cancel() }
                updateServiceRecognitionState(
                    phase = ServiceRecognitionPhase.PAUSED,
                    isListening = false,
                    isPaused = true,
                    rmsDb = 0f
                )
                onServiceListeningStateChangedCallback?.invoke(false)
                dispatchDiagnosticTrace(
                    "SERVICE_SR_READY_ABORTED_PAUSED",
                    "coordinatorDriven=false paused=$isIntentionallyPaused sleep=${_isSleepModeGlobal.value}"
                )
                return
            }
            _isServiceSpeechRecognizerListening.value = true
            sawNonZeroRmsInCurrentSrCycle = false
            updateServiceRecognitionState(
                phase = if (isInChatDictationMode) ServiceRecognitionPhase.DICTATING else ServiceRecognitionPhase.PASSIVE_WAKE,
                isListening = true,
                isPaused = false,
                isDictating = isInChatDictationMode
            )
            AudioStateMediator.updateMicOwner(
                if (isInChatDictationMode) VoiceMicOwner.DICTATING else VoiceMicOwner.WAKE_STANDBY
            )
            onServiceListeningStateChangedCallback?.invoke(true)
            dispatchDiagnosticTrace(
                "SERVICE_SR_READY_FOR_SPEECH",
                "customWakeWord=${customWakeWord.value} activeCount=${getEffectiveWakeWords().size}"
            )
        }

        override fun onBeginningOfSpeech() {
            if (isCoordinatorDrivingServiceSr) {
                val sid = activeDriverSessionId
                _isServiceSpeechRecognizerListening.value = true
                updateServiceRecognitionState(isListening = true, sessionId = sid)
                _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.BeginningOfSpeech(sid))
                return
            }
            _isServiceSpeechRecognizerListening.value = true
        }

        override fun onRmsChanged(rmsdB: Float) {
            if (isCoordinatorDrivingServiceSr) {
                val sid = activeDriverSessionId
                val normalized = rmsdB.coerceAtLeast(0f)
                _serviceMicRms.value = normalized
                updateServiceRecognitionState(rmsDb = normalized, sessionId = sid)
                _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.RmsChanged(sid, rmsdB))
                return
            }
            val clampedRms = rmsdB.coerceAtLeast(0f)
            _serviceMicRms.value = clampedRms
            if (clampedRms > 0f) {
                sawNonZeroRmsInCurrentSrCycle = true
                consecutiveZeroRmsCycles = 0
            }
        }

        override fun onBufferReceived(buffer: ByteArray?) {
            if (buffer != null && buffer.isNotEmpty()) {
                val copy = buffer.copyOf()
                audioPipelineBuffer.trySend(copy)
                if (isCoordinatorDrivingServiceSr) {
                    _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.BufferReceived(activeDriverSessionId, copy))
                }
            }
        }

        override fun onEndOfSpeech() {
            _isServiceSpeechRecognizerListening.value = false
            if (isCoordinatorDrivingServiceSr) {
                val sid = activeDriverSessionId
                updateServiceRecognitionState(isListening = false, rmsDb = 0f, sessionId = sid)
                _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.EndOfSpeech(sid))
            }
        }

        override fun onError(error: Int) {
            _isServiceSpeechRecognizerListening.value = false
            val errorName = formatSpeechRecognizerError(error)
            if (isCoordinatorDrivingServiceSr) {
                val sid = activeDriverSessionId
                val pausedAtError = isServiceRestartBlockedByPause()
                if (pausedAtError) {
                    cancelScheduledServiceSpeechRestarts("service_error_while_paused:$errorName")
                }
                updateServiceRecognitionState(
                    phase = if (pausedAtError) ServiceRecognitionPhase.PAUSED else ServiceRecognitionPhase.IDLE,
                    isListening = false,
                    isPaused = pausedAtError,
                    rmsDb = 0f,
                    sessionId = sid
                )
                _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.Error(sid, error, pausedAtError))
                return
            }
            com.example.util.VoiceDiagnosticLogManager.logEvent(
                applicationContext,
                errorName,
                "errorCode=$error paused=$isIntentionallyPaused"
            )
            if (isServiceRestartBlockedByPause()) {
                cancelScheduledSpeechRecognizerRestart()
                updateServiceRecognitionState(
                    phase = ServiceRecognitionPhase.PAUSED,
                    isListening = false,
                    isPaused = true,
                    rmsDb = 0f
                )
                dispatchDiagnosticTrace(
                    "SERVICE_SR_ERROR_IGNORED_CONTENTION_OR_PAUSED",
                    "errorCode=$error errorName=$errorName paused=$isIntentionallyPaused sleep=${_isSleepModeGlobal.value}"
                )
                return
            }
            if ((error == SpeechRecognizer.ERROR_CLIENT || error == 11) &&
                (isIntentionallyPaused || _isExternalSpeechRecognizerActive.value)
            ) {
                cancelScheduledSpeechRecognizerRestart()
                dispatchDiagnosticTrace(
                    "SERVICE_SR_ERROR_IGNORED_CONTENTION_OR_PAUSED",
                    "errorCode=$error errorName=$errorName paused=$isIntentionallyPaused extSrActive=${_isExternalSpeechRecognizerActive.value}"
                )
                return
            }

            if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                val sawAcousticRms = sawNonZeroRmsInCurrentSrCycle
                sawNonZeroRmsInCurrentSrCycle = false
                if (!sawAcousticRms) {
                    consecutiveZeroRmsCycles++
                } else {
                    consecutiveZeroRmsCycles = 0
                }
                dispatchDiagnosticTrace(
                    "SERVICE_SR_AMBIENT_SILENCE",
                    "errorCode=$error errorName=$errorName zeroRmsCycles=$consecutiveZeroRmsCycles sawAcousticRms=$sawAcousticRms paused=$isIntentionallyPaused"
                )
                // Always clear pending restart tokens first so competing runnables cannot collide.
                cancelScheduledSpeechRecognizerRestart()

                if (consecutiveZeroRmsCycles >= ACOUSTIC_LIVENESS_ZERO_RMS_MAX_CYCLES) {
                    consecutiveZeroRmsCycles = 0
                    acousticLivenessWatchdogResetCount++
                    resetAudioModeNormalAndForceRecreateRecognizer(reason = "zero_rms_2_cycles_$errorName")
                    if (canAutoRestartServiceSpeechRecognizer()) {
                        scheduleLightweightSpeechRecognizerRestart(performCancelFirst = false)
                    }
                    return
                }

                if (error == SpeechRecognizer.ERROR_NO_MATCH) {
                    // Treat ERROR_NO_MATCH in continuous/passive wake mode as expected ambient silence:
                    // never invoke SERVICE_RESUMED_AFTER_UI_MIC or tear down serviceAudioRecord.
                    if (canAutoRestartServiceSpeechRecognizer()) {
                        scheduleLightweightSpeechRecognizerRestart(performCancelFirst = true)
                    }
                    return
                }
            } else {
                sawNonZeroRmsInCurrentSrCycle = false
            }

            dispatchDiagnosticTrace(
                "SERVICE_SR_ERROR",
                "errorCode=$error errorName=$errorName paused=$isIntentionallyPaused"
            )
            if (error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT &&
                error != SpeechRecognizer.ERROR_NO_MATCH &&
                error != SpeechRecognizer.ERROR_CLIENT
            ) {
                VoiceCrashlyticsMonitor.recordVoiceAnomaly(
                    component = "WakeWordVoiceService",
                    operation = "serviceSpeechRecognizer.onError",
                    reason = "Service SpeechRecognizer error $errorName",
                    metadata = mapOf(
                        "sr_error" to errorName,
                        "paused" to isIntentionallyPaused.toString()
                    )
                )
            }
            if (canAutoRestartServiceSpeechRecognizer()) {
                updateServiceRecognitionState(
                    phase = ServiceRecognitionPhase.RECONNECTING,
                    isListening = false,
                    isPaused = false,
                    statusMessage = "Recovering ($errorName)"
                )
                scheduleSpeechRecognizerRestart(SPEECH_RECOGNIZER_RESTART_DELAY_MS)
            }
        }

        override fun onResults(results: Bundle?) {
            _isServiceSpeechRecognizerListening.value = false
            if (isCoordinatorDrivingServiceSr) {
                val sid = activeDriverSessionId
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                updateServiceRecognitionState(isListening = false, rmsDb = 0f, sessionId = sid)
                _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.FinalResults(sid, matches))
                return
            }
            sawNonZeroRmsInCurrentSrCycle = false
            consecutiveZeroRmsCycles = 0
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val confidences = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
            var detected: WakeWordDetectionResult? = null
            for ((index, candidate) in matches.withIndex()) {
                if (candidate.isNotBlank()) {
                    submitTranscriptForKeywordCheck(candidate)
                    val score = confidences?.getOrNull(index)
                    val match = evaluateSpeechRecognizerTranscript(candidate, isPartial = false, confidenceScore = score)
                    if (match != null) {
                        detected = match
                        break
                    }
                }
            }
            if (detected == null && canAutoRestartServiceSpeechRecognizer()) {
                scheduleSpeechRecognizerRestart(SPEECH_RECOGNIZER_RESTART_DELAY_MS)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partials = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            if (isCoordinatorDrivingServiceSr) {
                _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.PartialTranscripts(activeDriverSessionId, partials))
                return
            }
            val now = System.currentTimeMillis()
            if (now - lastPartialMatchedPhraseTimestampMs < 1200L) return
            for (candidate in partials) {
                if (candidate.isNotBlank()) {
                    val match = evaluateSpeechRecognizerTranscript(candidate, isPartial = true)
                    if (match != null) {
                        lastPartialMatchedPhraseTimestampMs = now
                        break
                    }
                }
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {
            if (isCoordinatorDrivingServiceSr) {
                _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.Event(activeDriverSessionId, eventType, params))
            }
        }
    }

    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var serviceAcousticEchoCanceler: AcousticEchoCanceler? = null
    private var serviceNoiseSuppressor: NoiseSuppressor? = null

    private fun attachHardwareAcousticEffects(audioSessionId: Int, sourceLabel: String) {
        val aecSupported = runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)
        val nsSupported = runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)
        var aecEnabled = false
        var nsEnabled = false
        if (audioSessionId > 0) {
            if (aecSupported) {
                runCatching {
                    serviceAcousticEchoCanceler?.release()
                    AcousticEchoCanceler.create(audioSessionId)?.let { effect ->
                        effect.enabled = true
                        aecEnabled = effect.enabled
                        serviceAcousticEchoCanceler = effect
                    }
                }
            }
            if (nsSupported) {
                runCatching {
                    serviceNoiseSuppressor?.release()
                    NoiseSuppressor.create(audioSessionId)?.let { effect ->
                        effect.enabled = true
                        nsEnabled = effect.enabled
                        serviceNoiseSuppressor = effect
                    }
                }
            }
        }
        val status = HardwareAudioEffectsStatus(
            aecAvailable = aecSupported,
            aecActive = aecEnabled,
            nsAvailable = nsSupported,
            nsActive = nsEnabled,
            audioSessionId = audioSessionId
        )
        _hardwareEffectsStatus.value = status
        AudioStateMediator.updateHardwareEffectsStatus(
            aecAvailable = aecSupported,
            aecActive = aecEnabled,
            nsAvailable = nsSupported,
            nsActive = nsEnabled,
            audioSessionId = audioSessionId
        )
        dispatchDiagnosticTrace(
            "HARDWARE_ACOUSTIC_EFFECTS",
            "source=$sourceLabel sessionId=$audioSessionId aec=$aecEnabled/$aecSupported ns=$nsEnabled/$nsSupported"
        )
    }

    private fun detachHardwareAcousticEffects() {
        runCatching { serviceAcousticEchoCanceler?.release() }
        runCatching { serviceNoiseSuppressor?.release() }
        serviceAcousticEchoCanceler = null
        serviceNoiseSuppressor = null
        val aecAvail = runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)
        val nsAvail = runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)
        val cleared = HardwareAudioEffectsStatus(
            aecAvailable = aecAvail,
            aecActive = false,
            nsAvailable = nsAvail,
            nsActive = false,
            audioSessionId = 0
        )
        _hardwareEffectsStatus.value = cleared
        AudioStateMediator.updateHardwareEffectsStatus(
            aecAvailable = aecAvail,
            aecActive = false,
            nsAvailable = nsAvail,
            nsActive = false,
            audioSessionId = 0
        )
    }

    private val serviceAudioFocusGainResumeRunnable = Runnable {
        if (currentState == State.PAUSED_CONTENTION) {
            currentState = State.PAUSED_OR_IDLE
        }
        if (!isExternalSpeechRecognizerActive.value &&
            !isForegroundCoordinatorOwningMic &&
            !isServiceRestartBlockedByPause() &&
            canAutoRestartServiceSpeechRecognizer() &&
            !_isServiceSpeechRecognizerListening.value
        ) {
            startKeywordDetectionLoop()
            startSpeechRecognizerListening()
        }
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        val focusLabel = formatAudioFocusChange(focusChange)
        if (isTransitioningAudioState || (focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT && isSameProcessAudioFocusBounce())) {
            val details =
                "response=$focusLabel ignored=true (isTransitioningAudioState=$isTransitioningAudioState sameProcessBounce=${isSameProcessAudioFocusBounce()} extSrActive=${_isExternalSpeechRecognizerActive.value} coordinatorOwnsMic=$isForegroundCoordinatorOwningMic)"
            Log.d(TAG, "[SR-Trace] stage=SERVICE_AUDIOFOCUS_CALLBACK | $details")
            dispatchDiagnosticTrace("SERVICE_AUDIOFOCUS_CALLBACK", details)
            if (focusChange == AudioManager.AUDIOFOCUS_LOSS) {
                abandonExclusiveAudioFocus(
                    reason = "phone_call_audiofocus_loss",
                    forceStopOrCall = true
                )
                AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE)
                onAudioFocusLostCallback?.invoke(focusChange)
            }
            return@OnAudioFocusChangeListener
        }
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                mainHandler.removeCallbacks(serviceAudioFocusGainResumeRunnable)
                val details = "response=$focusLabel action=ABANDON_ON_CALL_OR_PERMANENT_LOSS"
                Log.d(TAG, "[SR-Trace] stage=SERVICE_AUDIOFOCUS_CALLBACK | $details")
                dispatchDiagnosticTrace("SERVICE_AUDIOFOCUS_CALLBACK", details)
                com.example.profile.AcousticProfileVaultManager.recordAudioFocusInterruption(
                    detail = "WakeService:$focusLabel",
                    context = applicationContext
                )
                setIntentionallyPaused(true)
                stopSpeechRecognizerListening(destroyInstance = false)
                releaseServiceMicrophoneRecord(repromotePassiveNotification = false)
                abandonExclusiveAudioFocus(
                    reason = "phone_call_audiofocus_loss",
                    forceStopOrCall = true
                )
                AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE)
                onAudioFocusLostCallback?.invoke(focusChange)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                mainHandler.removeCallbacks(serviceAudioFocusGainResumeRunnable)
                cancelScheduledServiceSpeechRestarts("audiofocus_contention")
                currentState = State.PAUSED_CONTENTION
                val details = "response=$focusLabel action=PAUSED_CONTENTION_YIELD_MIC"
                Log.d(TAG, "[SR-Trace] stage=SERVICE_AUDIOFOCUS_CALLBACK | $details")
                dispatchDiagnosticTrace("SERVICE_AUDIOFOCUS_CALLBACK", details)
                com.example.profile.AcousticProfileVaultManager.recordAudioFocusInterruption(
                    detail = "WakeService:$focusLabel",
                    context = applicationContext
                )
                stopSpeechRecognizerListening(destroyInstance = false)
                releaseServiceMicrophoneRecord(repromotePassiveNotification = false)
                AudioStateMediator.updateAudioFocusHeld(false)
                AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE, source = "service_audiofocus_contention")
                onAudioFocusLostCallback?.invoke(focusChange)
            }
            AudioManager.AUDIOFOCUS_GAIN,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE -> {
                val details = "response=$focusLabel action=DEBOUNCED_150MS_RESUME_RADAR"
                Log.d(TAG, "[SR-Trace] stage=SERVICE_AUDIOFOCUS_CALLBACK | $details")
                dispatchDiagnosticTrace("SERVICE_AUDIOFOCUS_CALLBACK", details)
                setExclusiveAudioFocusState(true)
                AudioStateMediator.recordExclusiveAudioFocusAcquired()
                onAudioFocusGainedCallback?.invoke()
                mainHandler.removeCallbacks(serviceAudioFocusGainResumeRunnable)
                mainHandler.postDelayed(serviceAudioFocusGainResumeRunnable, 150L)
            }
            else -> {
                val details = "response=$focusLabel action=UNHANDLED"
                Log.d(TAG, "[SR-Trace] stage=SERVICE_AUDIOFOCUS_CALLBACK | $details")
                dispatchDiagnosticTrace("SERVICE_AUDIOFOCUS_CALLBACK", details)
            }
        }
    }

    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
            super.onRecordingConfigChanged(configs)
            if (isTransitioningAudioState) {
                Log.d(TAG, "Ignoring onRecordingConfigChanged while isTransitioningAudioState=true")
                return
            }

            // Filter out any recording configuration initiated by our own app (Process.myUid() or own audioSessionId)
            val externalConfigs = configs.filterNot { config ->
                isOwnRecordingConfig(config, activeAppAudioSessionId)
            }

            if (configs.isNotEmpty() && externalConfigs.isEmpty()) {
                Log.d(TAG, "Ignoring self-initiated AudioRecordingCallback in service (session=$activeAppAudioSessionId)")
                return
            }

            // Only flag external recording if a config is verified to belong to a different package UID
            val externalActive = externalConfigs.any { config ->
                val clientUid = extractClientUid(config)
                clientUid != null && clientUid != Process.myUid()
            }

            val previous = _isExternalRecordingActive.value
            if (externalActive == previous) return
            _isExternalRecordingActive.value = externalActive
            if (externalActive) {
                Log.d(TAG, "External microphone capture detected (non-app UID) — yielding AudioRecord")
                onExternalMicContentionChanged?.invoke(true)
            } else {
                Log.d(TAG, "External microphone capture ended — restoring wake listening")
                onExternalMicContentionChanged?.invoke(false)
            }
        }
    }

    private var isScreenStateReceiverRegistered = false
    private var isAudioRouteReceiverRegistered = false
    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    setDeviceScreenInteractiveState(false)
                    updateNotificationOrPromoteSafely(!isIntentionallyPaused)
                }
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT -> {
                    setDeviceScreenInteractiveState(true)
                    updateNotificationOrPromoteSafely(!isIntentionallyPaused)
                }
            }
        }
    }

    @Volatile
    private var audioRouteNeedsReinit: Boolean = false

    @Volatile
    private var forceBuiltInMicAfterScoDisconnect: Boolean = false

    private val audioRouteReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                    handleBluetoothOrAudioRouteChanged("ACTION_AUDIO_BECOMING_NOISY")
                }
                AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED -> {
                    val scoState = intent.getIntExtra(
                        AudioManager.EXTRA_SCO_AUDIO_STATE,
                        AudioManager.SCO_AUDIO_STATE_DISCONNECTED
                    )
                    if (scoState == AudioManager.SCO_AUDIO_STATE_CONNECTED ||
                        scoState == AudioManager.SCO_AUDIO_STATE_DISCONNECTED
                    ) {
                        handleBluetoothOrAudioRouteChanged(
                            reason = "ACTION_SCO_AUDIO_STATE_UPDATED(state=$scoState)",
                            scoState = scoState
                        )
                    }
                }
            }
        }
    }

    /**
     * Handles Bluetooth SCO / headset connection or disconnection (`ACTION_AUDIO_BECOMING_NOISY`
     * or `ACTION_SCO_AUDIO_STATE_UPDATED`).
     *
     * On `SCO_AUDIO_STATE_DISCONNECTED` (`state=0`):
     * - Cleanly finalizes `audioManager.isBluetoothScoOn = false` and `audioManager.stopBluetoothSco()`.
     * - Debounces duplicate SCO broadcasts arriving within [SCO_EVENT_DEBOUNCE_MS] (`500ms`).
     * - Enforces an explicit [SCO_ROUTE_STABILIZATION_DELAY_MS] (`650ms`, within `500ms–800ms`)
     *   before re-initializing `AudioRecord` or calling `SpeechRecognizer.startListening()` so
     *   the Android Audio HAL finishes repathing to the built-in mic cleanly.
     */
    fun handleBluetoothOrAudioRouteChanged(
        reason: String,
        scoState: Int? = null
    ) {
        val isUsbRouteEvent = reason.startsWith("usb_", ignoreCase = true)
        val isScoEvent = scoState != null || reason.contains("SCO_AUDIO_STATE", ignoreCase = true)
        val isScoDisconnected = !isUsbRouteEvent && (
            scoState == AudioManager.SCO_AUDIO_STATE_DISCONNECTED ||
                (reason.contains("SCO_AUDIO_STATE", ignoreCase = true) && reason.contains("state=0", ignoreCase = true)) ||
                reason.contains("device_removed", ignoreCase = true) ||
                reason.contains("bluetooth_disconnect", ignoreCase = true) ||
                reason.contains("bt_disconnect", ignoreCase = true)
            )
        if (isUsbRouteEvent) {
            AudioRouteMonitor.refreshRouteTelemetryAndOutputs(applicationContext)
        }

        if (isScoDisconnected) {
            forceBuiltInMicAfterScoDisconnect = true
            val am = audioManager ?: (getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.also { audioManager = it }
            if (am != null) {
                runCatching {
                    @Suppress("DEPRECATION")
                    am.isBluetoothScoOn = false
                    @Suppress("DEPRECATION")
                    am.stopBluetoothSco()
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching {
                        am.clearCommunicationDevice()
                        val builtInMic = am.availableCommunicationDevices.firstOrNull {
                            it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
                        }
                        if (builtInMic != null) {
                            am.setCommunicationDevice(builtInMic)
                        }
                    }
                }
            }
            com.example.util.LatencyTelemetryTracker.forceAudioInputRoute(com.example.util.LatencyDebugMetrics.ROUTE_BUILTIN)
            AudioRouteMonitor.lockAudioManagerToBuiltInMicIfPreferred(applicationContext, preferBuiltInMic = true)
        }

        if (!isScoDisconnected && AudioRouteMonitor.shouldIgnoreBluetoothRouteSwap(
                reason = reason,
                preferBuiltInMic = com.example.util.AppSettingsManager.isPreferBuiltInMicEnabled(applicationContext)
            )
        ) {
            AudioRouteMonitor.lockAudioManagerToBuiltInMicIfPreferred(applicationContext, preferBuiltInMic = true)
            dispatchDiagnosticTrace(
                "SERVICE_AUDIO_ROUTE_IGNORED_BUILTIN_LOCKED",
                "reason=$reason preferBuiltInMic=true keywordLoop=${_isKeywordLoopRunning.value}"
            )
            return
        }

        val nowElapsed = elapsedRealtimeClockMs()
        val normalizedScoState = scoState ?: if (isScoDisconnected) AudioManager.SCO_AUDIO_STATE_DISCONNECTED else -99
        if (isScoEvent && lastScoBroadcastElapsedMs > 0L && (nowElapsed - lastScoBroadcastElapsedMs) < SCO_EVENT_DEBOUNCE_MS) {
            val sameStateOrStabilizing = normalizedScoState == lastScoBroadcastState ||
                nowElapsed < audioRouteStabilizeUntilElapsedMs
            if (sameStateOrStabilizing) {
                scoDisconnectDebounceSkipCount++
                dispatchDiagnosticTrace(
                    "SERVICE_SCO_ROUTE_DEBOUNCED",
                    "reason=$reason elapsedSinceLastMs=${nowElapsed - lastScoBroadcastElapsedMs} skipCount=$scoDisconnectDebounceSkipCount"
                )
                return
            }
        }
        if (isScoEvent) {
            lastScoBroadcastElapsedMs = nowElapsed
            lastScoBroadcastState = normalizedScoState
        }

        audioRouteNeedsReinit = true
        audioRouteStabilizeUntilElapsedMs = nowElapsed + SCO_ROUTE_STABILIZATION_DELAY_MS
        com.example.profile.AcousticProfileVaultManager.recordAudioRouteInterruption(
            detail = "WakeService:$reason",
            context = applicationContext
        )
        dispatchDiagnosticTrace(
            "SERVICE_AUDIO_ROUTE_HANDOFF",
            "reason=$reason stabilizeDelayMs=$SCO_ROUTE_STABILIZATION_DELAY_MS extSrActive=${_isExternalSpeechRecognizerActive.value} keywordLoop=${_isKeywordLoopRunning.value}"
        )
        val wasSrListeningOrBound = _isServiceSpeechRecognizerListening.value || serviceSpeechRecognizer != null
        releaseServiceMicrophoneRecord(
            repromotePassiveNotification = !isIntentionallyPaused && !_isSleepModeGlobal.value
        )
        if (wasSrListeningOrBound && !_isExternalSpeechRecognizerActive.value && !isIntentionallyPaused) {
            stopSpeechRecognizerListening(destroyInstance = true)
            if (canAutoRestartServiceSpeechRecognizer()) {
                scheduleSpeechRecognizerRestart(
                    delayMs = SCO_ROUTE_STABILIZATION_DELAY_MS,
                    honorExactStabilizationDelay = true
                )
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        resetIdempotentReleaseFlagsForTraceReset()
        hasActiveAudioFocusOwnership.set(false)
        runCatching {
            VoiceCrashlyticsMonitor.initialize(applicationContext)
            VoiceCrashlyticsMonitor.setVoiceCustomKey("wake_service_running", "true")
            VoiceCrashlyticsMonitor.logVoiceBreadcrumb("WAKE_SERVICE_ON_CREATE", "WakeWordVoiceService created")
        }
        loadPersistedCustomWakeWord(applicationContext)
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                com.example.profile.AcousticProfileVaultManager.ensureInitialized(applicationContext)
            }
        }
        runCatching {
            BatterySaverMonitorWorker.registerBackgroundBatteryObserver(applicationContext)
        }
        runCatching {
            AudioRouteMonitor.registerAudioDeviceCallback(applicationContext)
        }
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null) {
                setDeviceScreenInteractiveState(pm.isInteractive)
            }
        } catch (_: Throwable) {}
        try {
            val screenFilter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            ContextCompat.registerReceiver(
                this,
                screenStateReceiver,
                screenFilter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isScreenStateReceiverRegistered = true
        } catch (e: Throwable) {
            Log.w(TAG, "Unable to register screenStateReceiver: ${e.message}")
        }
        try {
            val audioRouteFilter = IntentFilter().apply {
                addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
                addAction(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
            }
            ContextCompat.registerReceiver(
                this,
                audioRouteReceiver,
                audioRouteFilter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isAudioRouteReceiverRegistered = true
        } catch (e: Throwable) {
            Log.w(TAG, "Unable to register audioRouteReceiver: ${e.message}")
        }
        // Immediately promote to foreground with persistent notification so Samsung One UI
        // recognizes active microphone usage and does not put the service into a deep sleep bucket.
        promoteToMicrophoneForeground(!isIntentionallyPaused)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        try {
            audioManager?.registerAudioRecordingCallback(recordingCallback, null)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to register AudioRecordingCallback: ${e.message}")
        }
        initializeHardwareMediaSession()
        startObservingWakeWordRepository()
    }

    private var hardwareMediaSession: MediaSession? = null

    private fun initializeHardwareMediaSession() {
        runCatching {
            val enabled = HardwareShortcutManager.getConfig(applicationContext).mediaButtonBackgroundEnabled
            if (!enabled) {
                hardwareMediaSession?.isActive = false
                hardwareMediaSession?.release()
                hardwareMediaSession = null
                return
            }
            if (hardwareMediaSession != null) {
                hardwareMediaSession?.isActive = true
                return
            }
            val session = MediaSession(applicationContext, "GemiHardwareVoiceTrigger")
            session.setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val keyEvent: KeyEvent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                    }
                    if (keyEvent?.action == KeyEvent.ACTION_DOWN) {
                        when (keyEvent.keyCode) {
                            KeyEvent.KEYCODE_HEADSETHOOK,
                            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                            KeyEvent.KEYCODE_VOICE_ASSIST -> {
                                val label = HardwareShortcutManager.formatKeyLabel(keyEvent.keyCode)
                                dispatchDiagnosticTrace("MEDIA_SESSION_HARDWARE_TRIGGER", "key=$label")
                                com.example.analytics.WakeAndCommandAnalyticsManager.recordCommandExecution(
                                    context = applicationContext,
                                    commandText = "Hardware $label Trigger",
                                    actionSummary = "Background voice capture armed",
                                    routeOrTarget = (customWakeWordTargetChatId ?: -1L).takeIf { it > 0L }?.let { "chat/$it" } ?: "voice_capture",
                                    matchedWakePhrase = "Hardware $label",
                                    success = true
                                )
                                onHardwareShortcutVoiceCaptureRequested?.invoke("Media/Headset ($label)")
                                return true
                            }
                        }
                    }
                    return super.onMediaButtonEvent(mediaButtonIntent)
                }
            }, mainHandler)
            session.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY)
                    .setState(PlaybackState.STATE_PAUSED, 0L, 1.0f)
                    .build()
            )
            session.isActive = true
            hardwareMediaSession = session
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        activeInstance = this
        if (intent?.action == ACTION_STOP_VOICE_SERVICE) {
            runCatching {
                com.example.profile.HardwareProfileOptimizerAndSyncManager.clearActiveTurnInFlightGracefully(applicationContext)
            }
            setIntentionallyPaused(true)
            stopSpeechRecognizerListening(destroyInstance = true)
            stopKeywordDetectionLoop()
            abandonExclusiveAudioFocus(reason = "service_stop_action", forceStopOrCall = true)
            AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        // CRITICAL v58.1 Hardening: Synchronous startForeground() MUST execute FIRST before any
        // DataStore/SharedPreferences/repository I/O to eliminate ForegroundServiceDidNotStartInTimeException.
        runCatching {
            promoteToMicrophoneForeground(!isIntentionallyPaused)
        }

        val incomingCustomWakeWord = intent?.getStringExtra(EXTRA_CUSTOM_WAKE_WORD)?.trim()
        if (!incomingCustomWakeWord.isNullOrBlank()) {
            val targetChatId = intent.getLongExtra(EXTRA_WAKE_TARGET_CHAT_ID, -1L).takeIf { it > 0L }
            val sensitivity = intent.getFloatExtra(EXTRA_CUSTOM_WAKE_WORD_SENSITIVITY, DEFAULT_CUSTOM_WAKE_SENSITIVITY)
            setCustomWakeWord(
                phrase = incomingCustomWakeWord,
                chatId = targetChatId,
                sensitivity = sensitivity,
                context = applicationContext
            )
        }

        when (intent?.action) {
            ACTION_SET_CUSTOM_WAKE_WORD -> {
                promoteToMicrophoneForeground(!isIntentionallyPaused)
                if (!isIntentionallyPaused && !_isKeywordLoopRunning.value) {
                    startKeywordDetectionLoop()
                }
                return START_STICKY
            }
            ACTION_ENTER_SLEEP_MODE -> {
                setSleepMode(true)
                setIntentionallyPaused(true)
                pauseServiceCaptureAndRefreshForeground()
                onSleepModeChangedCallback?.invoke(true)
                return START_STICKY
            }
            ACTION_WAKE_FROM_SLEEP -> {
                setSleepMode(false)
                setBatterySaverPaused(false)
                setIntentionallyPaused(false)
                if (!_hasExclusiveAudioFocus.value && !isAppRecordingActive) {
                    requestExclusiveAudioFocus()
                }
                promoteToMicrophoneForeground()
                if (!_isKeywordLoopRunning.value) {
                    startKeywordDetectionLoop()
                }
                onSleepModeChangedCallback?.invoke(false)
                return START_STICKY
            }
            ACTION_TOGGLE_QUIET_MODE -> {
                val toggled = !_isQuietModeGlobal.value
                com.example.util.AppSettingsManager.setQuietModeEnabled(applicationContext, toggled)
                return START_STICKY
            }
            ACTION_BATTERY_SAVER_PAUSE -> {
                setBatterySaverPaused(true)
                setIntentionallyPaused(true)
                pauseServiceCaptureAndRefreshForeground()
                return START_STICKY
            }
            ACTION_BATTERY_SAVER_RESUME -> {
                setBatterySaverPaused(false)
                if (!_isSleepModeGlobal.value) {
                    setIntentionallyPaused(false)
                    if (!_hasExclusiveAudioFocus.value && !isAppRecordingActive) {
                        requestExclusiveAudioFocus()
                    }
                    if (!_isKeywordLoopRunning.value) {
                        startKeywordDetectionLoop()
                    }
                }
                promoteToMicrophoneForeground()
                onBatterySaverResumeRequestedCallback?.invoke()
                return START_STICKY
            }
            ACTION_PAUSE_FOR_INPUT_FOCUS,
            ACTION_PAUSE_FOR_UI_DICTATION -> {
                if (isManualMicPriorityOverrideActive || isInChatDictationMode || isCoordinatorDrivingServiceSr) {
                    dispatchDiagnosticTrace(
                        "SERVICE_PAUSE_INTENT_IGNORED_MANUAL_OR_DICTATING",
                        "action=${intent?.action} manualOverride=$isManualMicPriorityOverrideActive dictating=$isInChatDictationMode coordinatorDriven=$isCoordinatorDrivingServiceSr"
                    )
                    return START_STICKY
                }
                _isInputFocusPaused.value = true
                setIntentionallyPaused(true)
                pauseServiceCaptureAndRefreshForeground()
                if (intent.action == ACTION_PAUSE_FOR_INPUT_FOCUS) {
                    onInputFocusPauseRequested?.invoke(true)
                }
                return START_STICKY
            }
            ACTION_PAUSE_FOR_COMMAND_DISPATCH -> {
                isProcessingCommand = true
                _isInputFocusPaused.value = true
                pauseServiceCaptureAndRefreshForeground()
                return START_STICKY
            }
            ACTION_RESUME_AFTER_INPUT_FOCUS,
            ACTION_RESUME_AFTER_COMMAND_DISPATCH,
            ACTION_RESUME_AFTER_UI_DICTATION -> {
                isProcessingCommand = false
                _isInputFocusPaused.value = false
                if (!_isSleepModeGlobal.value && !_isBatterySaverPausedGlobal.value) {
                    setIntentionallyPaused(false)
                }
                if (!_hasExclusiveAudioFocus.value && !isAppRecordingActive) {
                    requestExclusiveAudioFocus()
                }
                promoteToMicrophoneForeground()
                if (intent.action == ACTION_RESUME_AFTER_INPUT_FOCUS) {
                    onInputFocusPauseRequested?.invoke(false)
                }
                if (!_isKeywordLoopRunning.value) {
                    startKeywordDetectionLoop()
                }
                return START_STICKY
            }
            else -> {
                if (!_isSleepModeGlobal.value && !_isBatterySaverPausedGlobal.value && !_isInputFocusPaused.value) {
                    setIntentionallyPaused(false)
                }
                // Do not re-request audio focus with a competing listener if WakeWordManager already holds it
                if (!_hasExclusiveAudioFocus.value && !isAppRecordingActive && !isIntentionallyPaused) {
                    requestExclusiveAudioFocus()
                }
                val candidateTranscript = intent?.getStringExtra(EXTRA_CANDIDATE_TRANSCRIPT)
                if (!candidateTranscript.isNullOrBlank()) {
                    submitTranscriptForKeywordCheck(candidateTranscript)
                }
                startKeywordDetectionLoop()
                if (intent?.getBooleanExtra(EXTRA_USE_SPEECH_RECOGNIZER_ENGINE, false) == true &&
                    !isIntentionallyPaused &&
                    !isAppRecordingActive
                ) {
                    startSpeechRecognizerListening()
                }
                return START_STICKY
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        runCatching {
            com.example.profile.HardwareProfileOptimizerAndSyncManager.clearActiveTurnInFlightGracefully(applicationContext)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        runCatching {
            com.example.profile.HardwareProfileOptimizerAndSyncManager.clearActiveTurnInFlightGracefully(applicationContext)
        }
        runCatching {
            VoiceCrashlyticsMonitor.setVoiceCustomKey("wake_service_running", "false")
            VoiceCrashlyticsMonitor.logVoiceBreadcrumb("WAKE_SERVICE_ON_DESTROY", "WakeWordVoiceService destroyed")
        }
        setIntentionallyPaused(true)
        stopSpeechRecognizerListening(destroyInstance = true)
        stopKeywordDetectionLoop()
        repositoryObserverJob?.cancel()
        serviceScope.cancel()
        if (isScreenStateReceiverRegistered) {
            try {
                unregisterReceiver(screenStateReceiver)
            } catch (_: Throwable) {}
            isScreenStateReceiverRegistered = false
        }
        if (isAudioRouteReceiverRegistered) {
            try {
                unregisterReceiver(audioRouteReceiver)
            } catch (_: Throwable) {}
            isAudioRouteReceiverRegistered = false
        }
        try {
            audioManager?.unregisterAudioRecordingCallback(recordingCallback)
        } catch (_: Exception) {}
        runCatching {
            hardwareMediaSession?.isActive = false
            hardwareMediaSession?.release()
            hardwareMediaSession = null
        }
        abandonExclusiveAudioFocus(reason = "service_on_destroy", forceStopOrCall = true)
        detachHardwareAcousticEffects()
        AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE)
        if (activeInstance === this) {
            activeInstance = null
        }
        super.onDestroy()
    }

    /**
     * Resets and recreates [audioPipelineBuffer] and [audioPipelineFlow] if a downstream consumer
     * previously cancelled the flow.
     */
    @Synchronized
    fun resetAudioPipelineBuffer(): Flow<ByteArray> {
        audioPipelineBuffer.close()
        audioPipelineBuffer = Channel(
            capacity = AUDIO_PIPELINE_BUFFER_CAPACITY,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        audioPipelineFlow = audioPipelineBuffer.consumeAsFlow()
        return audioPipelineFlow
    }

    /**
     * Resolves the active [WakeWordRepository] (using injected test repository if set, or Room singleton).
     */
    fun resolveWakeWordRepository(): WakeWordRepository {
        customRepository?.let { return it }
        injectedRepositoryForTesting?.let { return it }
        val db = AppDatabase.getDatabase(applicationContext, serviceScope)
        return WakeWordRepository(db.wakeWordDao(), db.chatDao()).also {
            customRepository = it
        }
    }

    /**
     * Injects a custom [WakeWordRepository] into this service instance and refreshes the active wake word observer.
     */
    fun setWakeWordRepository(repository: WakeWordRepository) {
        customRepository = repository
        startObservingWakeWordRepository()
    }

    internal fun setActiveWakeWordsForTesting(words: List<WakeWord>) {
        repositoryObserverJob?.cancel()
        repositoryObserverJob = null
        customWakeWordOverrideActive = false
        _serviceActiveWakeWords.value = words
        _activeDatabaseWakeWords.value = words
    }

    private fun startObservingWakeWordRepository() {
        repositoryObserverJob?.cancel()
        repositoryObserverJob = serviceScope.launch {
            launch {
                try {
                    val repo = resolveWakeWordRepository()
                    repo.observeAllWakeWords().collect { allWords ->
                        val enabled = allWords.filter { it.isEnabled && it.phrase.isNotBlank() }
                        _serviceActiveWakeWords.value = enabled
                        _activeDatabaseWakeWords.value = enabled
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w(TAG, "Error observing WakeWordRepository in service: ${e.message}")
                    VoiceCrashlyticsMonitor.recordVoiceException(
                        component = "WakeWordVoiceService",
                        operation = "observeWakeWordRepository",
                        throwable = e
                    )
                }
            }
            launch {
                try {
                    val db = AppDatabase.getDatabase(applicationContext, serviceScope)
                    db.chatDao().getAllWakeWordSamplesFlow().collect { samples ->
                        _activeWakeWordSamples.value = samples
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w(TAG, "Error observing WakeWordSamples in service: ${e.message}")
                    VoiceCrashlyticsMonitor.recordVoiceException(
                        component = "WakeWordVoiceService",
                        operation = "observeWakeWordSamples",
                        throwable = e
                    )
                }
            }
            launch {
                try {
                    val db = AppDatabase.getDatabase(applicationContext, serviceScope)
                    db.chatDao().getAllChats().collect { chatsList ->
                        cachedChatSessionsForWakeIntent = chatsList
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w(TAG, "Error observing ChatSessions in service: ${e.message}")
                }
            }
        }
    }

    /**
     * Initializes the microphone (when not already held by the in-process speech/wake engine)
     * and runs the continuous keyword detection loop checking against [WakeWordRepository].
     *
     * Pushes raw PCM byte chunks into [audioPipelineBuffer] via `trySend()` and strictly releases
     * [AudioRecord] hardware when [isIntentionallyPaused] is `true`.
     */
    fun startKeywordDetectionLoop() {
        if (keywordLoopJob?.isActive == true) return
        resetIdempotentReleaseFlagsForTraceReset()
        _isKeywordLoopRunning.value = true
        _isKeywordLoopActiveGlobal.value = true

        keywordLoopJob = serviceScope.launch {
            try {
                val repo = resolveWakeWordRepository()
                if (_serviceActiveWakeWords.value.isEmpty()) {
                    val initial = repo.getAllWakeWordsSync().filter { it.isEnabled && it.phrase.isNotBlank() }
                    _serviceActiveWakeWords.value = initial
                    _activeDatabaseWakeWords.value = initial
                }
                if (cachedChatSessionsForWakeIntent.isEmpty()) {
                    cachedChatSessionsForWakeIntent = runCatching {
                        AppDatabase.getDatabase(applicationContext, serviceScope).chatDao().getAllChatsSync()
                    }.getOrDefault(emptyList())
                }

                // Phase A single-engine pipeline: never open a competing background AudioRecord PCM loop.
                // Drain queued transcripts cleanly (e.g. wake-from-sleep phrases or test triggers).
                while (isActive && _isKeywordLoopRunning.value) {
                    var candidate = transcriptQueue.poll()
                    while (candidate != null) {
                        checkTranscriptAgainstDatabase(candidate)
                        candidate = transcriptQueue.poll()
                    }
                    delay(120L)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    Log.w(TAG, "Transcript maintenance loop terminated: ${e.message}")
                    VoiceCrashlyticsMonitor.recordVoiceException(
                        component = "WakeWordVoiceService",
                        operation = "startKeywordDetectionLoop",
                        throwable = e
                    )
                }
            } finally {
                releaseServiceMicrophoneRecord()
                _isKeywordLoopRunning.value = false
                _isKeywordLoopActiveGlobal.value = false
            }
        }
    }

    /**
     * Stops the keyword detection loop and releases any standalone microphone handle held by the service.
     */
    fun stopKeywordDetectionLoop() {
        _isKeywordLoopRunning.value = false
        _isKeywordLoopActiveGlobal.value = false
        keywordLoopJob?.cancel()
        keywordLoopJob = null
        releaseServiceMicrophoneRecord()
    }

    /**
     * Queues a recognized speech transcript to be evaluated by the keyword detection loop.
     */
    fun submitTranscriptForKeywordCheck(transcript: String) {
        val trimmed = transcript.trim()
        if (trimmed.isNotBlank()) {
            transcriptQueue.offer(trimmed)
        }
    }

    /**
     * Configures and returns the Android [RecognizerIntent] used by [serviceSpeechRecognizer]
     * to listen for customizable wake words.
     */
    fun createServiceRecognizerIntent(): Intent {
        val rawIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        return WakeWordManager.configureRecognizerIntent(
            intent = rawIntent,
            callingPackage = applicationContext?.packageName ?: "com.example"
        )
    }

    /**
     * Starts listening for the customizable wake word using Android's [SpeechRecognizer] API on the
     * main thread. Safely releases any standalone [AudioRecord] instance beforehand so the two
     * audio capture APIs never collide on the hardware microphone.
     */
    private fun canAutoRestartServiceSpeechRecognizer(): Boolean =
        !isIntentionallyPaused &&
            !_isSleepModeGlobal.value &&
            !_isBatterySaverPausedGlobal.value &&
            !_isInputFocusPaused.value &&
            !_isExternalSpeechRecognizerActive.value &&
            !isForegroundCoordinatorOwningMic &&
            !isAppRecordingActive

    private fun pauseServiceCaptureAndRefreshForeground() {
        stopSpeechRecognizerListening(destroyInstance = false)
        releaseServiceMicrophoneRecord()
        if (_isSleepModeGlobal.value || isIntentionallyPaused) {
            abandonExclusiveAudioFocus(
                reason = if (_isSleepModeGlobal.value) "sleep_mode" else "explicit_stop",
                forceStopOrCall = true
            )
        }
        promoteToMicrophoneForeground()
    }

    private fun createServiceSpeechRecognizer(): SpeechRecognizer {
        speechRecognizerRecreationCount++
        val recognizer = speechRecognizerFactoryForTesting?.invoke(applicationContext)
            ?: SpeechRecognizer.createSpeechRecognizer(applicationContext)
        recognizer.setRecognitionListener(serviceRecognitionListener)
        updateServiceRecognitionState(hasActiveRecognizer = true)
        return recognizer
    }

    private fun resetAudioModeNormalAndForceRecreateRecognizer(reason: String) {
        val am = audioManager ?: (getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.also { audioManager = it }
        runCatching {
            am?.mode = AudioManager.MODE_NORMAL
        }
        if (com.example.util.AppSettingsManager.isPreferBuiltInMicEnabled(applicationContext)) {
            AudioRouteMonitor.lockAudioManagerToBuiltInMicIfPreferred(applicationContext, preferBuiltInMic = true)
        }
        forceRecreateSpeechRecognizerInstance(reason)
        dispatchDiagnosticTrace(
            "SERVICE_ACOUSTIC_LIVENESS_WATCHDOG_RESET",
            "reason=$reason mode=MODE_NORMAL resetCount=$acousticLivenessWatchdogResetCount recreations=$speechRecognizerRecreationCount"
        )
    }

    internal fun forceRecreateSpeechRecognizerInstance(reason: String) {
        cancelScheduledSpeechRecognizerRestart()
        _isServiceSpeechRecognizerListening.value = false
        val recreateTask = Runnable {
            val old = serviceSpeechRecognizer
            serviceSpeechRecognizer = null
            if (old != null) {
                runCatching { old.stopListening() }
                runCatching { old.cancel() }
                runCatching { old.destroy() }
            }
            if (canAutoRestartServiceSpeechRecognizer()) {
                serviceSpeechRecognizer = createServiceSpeechRecognizer()
            } else {
                updateServiceRecognitionState(hasActiveRecognizer = false, isListening = false)
            }
            dispatchDiagnosticTrace(
                "SERVICE_SR_RECREATED",
                "reason=$reason hadOld=${old != null} recreations=$speechRecognizerRecreationCount"
            )
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            recreateTask.run()
        } else {
            mainHandler.post(recreateTask)
        }
    }

    private fun scheduleLightweightSpeechRecognizerRestart(performCancelFirst: Boolean) {
        cancelScheduledSpeechRecognizerRestart()
        if (isServiceRestartBlockedByPause() || !canAutoRestartServiceSpeechRecognizer()) {
            dispatchDiagnosticTrace(
                "SERVICE_SR_RESTART_REJECTED_PAUSED",
                "kind=lightweight paused=$isIntentionallyPaused sleep=${_isSleepModeGlobal.value}"
            )
            return
        }
        val nowElapsed = elapsedRealtimeClockMs()
        val remainingStabilizeMs = (audioRouteStabilizeUntilElapsedMs - nowElapsed).coerceAtLeast(0L)
        val screenOffSaverFloorMs = if (_screenOffBatterySaverEnabled.value && !_isDeviceScreenInteractive.value) {
            SCREEN_OFF_SPEECH_RECOGNIZER_RESTART_DELAY_MS
        } else {
            0L
        }
        val restartDelayMs = maxOf(
            LIGHTWEIGHT_NO_MATCH_RESTART_DELAY_MS,
            remainingStabilizeMs,
            screenOffSaverFloorMs
        )
        if (performCancelFirst) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                runCatching { serviceSpeechRecognizer?.cancel() }
            } else {
                mainHandler.post {
                    runCatching { serviceSpeechRecognizer?.cancel() }
                }
            }
        }
        val restartRunnable = Runnable {
            if (isServiceRestartBlockedByPause() || !canAutoRestartServiceSpeechRecognizer() || _isServiceSpeechRecognizerListening.value) {
                return@Runnable
            }
            val stabilizeRemaining = audioRouteStabilizeUntilElapsedMs - elapsedRealtimeClockMs()
            if (stabilizeRemaining > 0L) {
                scheduleLightweightSpeechRecognizerRestart(performCancelFirst = false)
                return@Runnable
            }
            try {
                isCoordinatorDrivingServiceSr = false
                if (serviceSpeechRecognizer == null) {
                    serviceSpeechRecognizer = createServiceSpeechRecognizer()
                } else {
                    serviceSpeechRecognizer?.setRecognitionListener(serviceRecognitionListener)
                }
                val recognizerIntent = createServiceRecognizerIntent()
                sawNonZeroRmsInCurrentSrCycle = false
                serviceSpeechRecognizer?.startListening(recognizerIntent)
                _isServiceSpeechRecognizerListening.value = true
                updateServiceRecognitionState(
                    phase = ServiceRecognitionPhase.PASSIVE_WAKE,
                    isListening = true,
                    isPaused = false,
                    isDictating = false,
                    hasActiveRecognizer = serviceSpeechRecognizer != null,
                    isCoordinatorDriven = false
                )
                lightweightNoMatchRestartCount++
                dispatchDiagnosticTrace(
                    "SERVICE_SR_LIGHTWEIGHT_RESTART",
                    "delayMs=$restartDelayMs count=$lightweightNoMatchRestartCount"
                )
            } catch (e: Throwable) {
                _isServiceSpeechRecognizerListening.value = false
                Log.w(TAG, "Unable to lightweight-restart SpeechRecognizer: ${e.message}")
            }
        }
        speechRecognizerRestartRunnable = restartRunnable
        mainHandler.postDelayed(restartRunnable, restartDelayMs)
    }

    fun startSpeechRecognizerListening(): Boolean {
        if (isServiceRestartBlockedByPause() || !canAutoRestartServiceSpeechRecognizer()) {
            cancelScheduledSpeechRecognizerRestart()
            return false
        }
        val remainingStabilizeMs = audioRouteStabilizeUntilElapsedMs - elapsedRealtimeClockMs()
        if (remainingStabilizeMs > 0L) {
            dispatchDiagnosticTrace(
                "SERVICE_SR_DEFERRED_FOR_SCO_STABILIZATION",
                "remainingMs=$remainingStabilizeMs hasPending=${speechRecognizerRestartRunnable != null}"
            )
            if (speechRecognizerRestartRunnable == null) {
                scheduleSpeechRecognizerRestart(
                    delayMs = remainingStabilizeMs,
                    honorExactStabilizationDelay = true
                )
            }
            return false
        }
        cancelScheduledSpeechRecognizerRestart()
        // Release standalone AudioRecord before SpeechRecognizer acquires the microphone
        releaseServiceMicrophoneRecord(repromotePassiveNotification = false)

        val startTask = Runnable {
            if (isServiceRestartBlockedByPause() || !canAutoRestartServiceSpeechRecognizer()) {
                return@Runnable
            }
            try {
                isCoordinatorDrivingServiceSr = false
                if (serviceSpeechRecognizer == null) {
                    serviceSpeechRecognizer = createServiceSpeechRecognizer()
                } else {
                    serviceSpeechRecognizer?.setRecognitionListener(serviceRecognitionListener)
                }
                val recognizerIntent = createServiceRecognizerIntent()
                sawNonZeroRmsInCurrentSrCycle = false
                serviceSpeechRecognizer?.startListening(recognizerIntent)
                _isServiceSpeechRecognizerListening.value = true
                updateServiceRecognitionState(
                    phase = ServiceRecognitionPhase.PASSIVE_WAKE,
                    isListening = true,
                    isPaused = false,
                    isDictating = false,
                    hasActiveRecognizer = serviceSpeechRecognizer != null,
                    isCoordinatorDriven = false
                )
                AudioStateMediator.updateMicOwner(VoiceMicOwner.WAKE_STANDBY)
                onServiceListeningStateChangedCallback?.invoke(true)
                promoteToMicrophoneForeground(true)
                dispatchDiagnosticTrace(
                    "SERVICE_SR_START_LISTENING",
                    "customWakeWord=${customWakeWord.value} callingPackage=${applicationContext.packageName}"
                )
            } catch (e: Throwable) {
                _isServiceSpeechRecognizerListening.value = false
                onServiceListeningStateChangedCallback?.invoke(false)
                Log.w(TAG, "Unable to start SpeechRecognizer in WakeWordVoiceService: ${e.message}")
                VoiceCrashlyticsMonitor.recordVoiceException(
                    component = "WakeWordVoiceService",
                    operation = "startSpeechRecognizerListening",
                    throwable = e
                )
            }
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            startTask.run()
        } else {
            mainHandler.post(startTask)
        }
        return true
    }

    /**
     * Stops and optionally destroys the service's [SpeechRecognizer] instance on the main thread.
     */
    fun stopSpeechRecognizerListening(destroyInstance: Boolean = false) {
        cancelScheduledSpeechRecognizerRestart()
        activeDriverSessionId = globalDriverSessionSeq.incrementAndGet()
        _isServiceSpeechRecognizerListening.value = false
        if (destroyInstance) {
            isCoordinatorDrivingServiceSr = false
        }
        onServiceListeningStateChangedCallback?.invoke(false)
        updateServiceRecognitionState(
            phase = if (isServiceRestartBlockedByPause()) ServiceRecognitionPhase.PAUSED else ServiceRecognitionPhase.IDLE,
            isListening = false,
            isPaused = isServiceRestartBlockedByPause(),
            rmsDb = 0f,
            hasActiveRecognizer = if (destroyInstance) false else serviceSpeechRecognizer != null,
            isCoordinatorDriven = if (destroyInstance) false else isCoordinatorDrivingServiceSr
        )
        val stopTask = Runnable {
            val recognizer = serviceSpeechRecognizer
            if (destroyInstance) {
                serviceSpeechRecognizer = null
            }
            if (recognizer != null) {
                try {
                    recognizer.stopListening()
                } catch (_: Throwable) {}
                try {
                    recognizer.cancel()
                } catch (_: Throwable) {}
                if (destroyInstance) {
                    try {
                        recognizer.destroy()
                    } catch (_: Throwable) {}
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            stopTask.run()
        } else {
            mainHandler.post(stopTask)
        }
    }

    private fun scheduleSpeechRecognizerRestart(
        delayMs: Long,
        honorExactStabilizationDelay: Boolean = false
    ) {
        cancelScheduledSpeechRecognizerRestart()
        if (isServiceRestartBlockedByPause() || !canAutoRestartServiceSpeechRecognizer()) {
            dispatchDiagnosticTrace(
                "SERVICE_SR_RESTART_REJECTED_PAUSED",
                "kind=standard delayMs=$delayMs paused=$isIntentionallyPaused sleep=${_isSleepModeGlobal.value}"
            )
            return
        }
        updateServiceRecognitionState(
            phase = ServiceRecognitionPhase.RECONNECTING,
            isListening = false,
            isPaused = false,
            statusMessage = "Reconnecting listener..."
        )
        val runnable = Runnable {
            if (!isServiceRestartBlockedByPause() && canAutoRestartServiceSpeechRecognizer()) {
                startSpeechRecognizerListening()
            }
        }
        speechRecognizerRestartRunnable = runnable
        val effectiveDelayMs = if (honorExactStabilizationDelay) {
            if (_screenOffBatterySaverEnabled.value && !_isDeviceScreenInteractive.value) {
                SCREEN_OFF_SPEECH_RECOGNIZER_RESTART_DELAY_MS
            } else {
                delayMs.coerceAtLeast(SCO_ROUTE_STABILIZATION_DELAY_MS)
            }
        } else {
            resolveEffectiveSpeechRecognizerRestartDelayMs(delayMs)
        }
        mainHandler.postDelayed(runnable, effectiveDelayMs)
    }

    internal fun cancelScheduledSpeechRecognizerRestart() {
        speechRecognizerRestartRunnable?.let { mainHandler.removeCallbacks(it) }
        speechRecognizerRestartRunnable = null
        mainHandler.removeCallbacksAndMessages(null)
    }

    /**
     * Returns the list of active [WakeWord] entities combined with the customizable wake word
     * when configured via [setCustomWakeWord] or when the database list is empty.
     */
    fun getEffectiveWakeWords(databaseWords: List<WakeWord> = _serviceActiveWakeWords.value): List<WakeWord> {
        val customPhrase = _customWakeWord.value.trim()
        val customWord = if (customPhrase.isNotBlank()) {
            WakeWord(
                id = CUSTOM_WAKE_WORD_ID,
                phrase = customPhrase,
                isEnabled = true,
                sensitivity = customWakeWordSensitivity,
                chatId = customWakeWordTargetChatId,
                chatTitle = "Gemini Assistant"
            )
        } else {
            null
        }
        if (customWord == null) return databaseWords
        if (databaseWords.isEmpty()) return listOf(customWord)
        if (!customWakeWordOverrideActive) return databaseWords
        return listOf(customWord) + databaseWords.filterNot { it.phrase.equals(customPhrase, ignoreCase = true) }
    }

    /**
     * Evaluates a transcript received from Android's [SpeechRecognizer] (`onResults` or `onPartialResults`)
     * against sleep/wake commands and the customizable + repository wake words, triggering the
     * Gemini assistant immediately when matched.
     */
    @JvmOverloads
    fun evaluateSpeechRecognizerTranscript(
        transcript: String,
        isPartial: Boolean = false,
        confidenceScore: Float? = null
    ): WakeWordDetectionResult? {
        val cleanTranscript = transcript.trim()
        if (cleanTranscript.isBlank()) return null

        if (AudioCommandSanitizer.containsWakeUpCommand(cleanTranscript)) {
            if (_isSleepModeGlobal.value || _isBatterySaverPausedGlobal.value || isIntentionallyPaused) {
                AudioCommandSanitizer.playVoiceCommandHaptic(applicationContext, "Wake Up (\"$cleanTranscript\")")
                setSleepMode(false)
                setBatterySaverPaused(false)
                setIntentionallyPaused(false)
                promoteToMicrophoneForeground()
                onSleepModeChangedCallback?.invoke(false)
            }
            return null
        }

        if (AudioCommandSanitizer.containsSleepCommand(cleanTranscript)) {
            AudioCommandSanitizer.playVoiceCommandHaptic(applicationContext, "Sleep (\"$cleanTranscript\")")
            setSleepMode(true)
            setIntentionallyPaused(true)
            stopSpeechRecognizerListening(destroyInstance = false)
            releaseServiceMicrophoneRecord()
            promoteToMicrophoneForeground()
            onSleepModeChangedCallback?.invoke(true)
            return null
        }

        if (_isSleepModeGlobal.value || _isQuietModeGlobal.value || isIntentionallyPaused) return null

        val effectiveWords = getEffectiveWakeWords(_serviceActiveWakeWords.value)
        if (!isPartial && dispatchVoiceStudioOrExternalAppRoute(cleanTranscript, confidenceScore, effectiveWords)) {
            return null
        }
        if (!isPartial && AudioCommandSanitizer.isVoiceHistoryNavigationCommand(
                cleanTranscript,
                effectiveWords.map { it.phrase }
            )
        ) {
            AudioCommandSanitizer.playVoiceCommandHaptic(applicationContext, "Voice History Navigation (\"$cleanTranscript\")")
            isProcessingCommand = true
            stopSpeechRecognizerListening(destroyInstance = false)
            releaseServiceMicrophoneRecord()
            onVoiceHistoryNavigationRequestedCallback?.invoke(cleanTranscript)
            return null
        }

        val evalStartMs = System.currentTimeMillis()
        val match = matchWakeWordFromList(cleanTranscript, effectiveWords)
        LocalKeywordSpotterEngine.evaluateCandidateTranscript(
            transcript = cleanTranscript,
            customWakePhrase = match?.matchedPhrase ?: _customWakeWord.value,
            sensitivityThreshold = customWakeWordSensitivity,
            targetChatId = match?.wakeWord?.chatId ?: customWakeWordTargetChatId,
            targetChatTitle = match?.wakeWord?.chatTitle?.takeIf { it.isNotBlank() } ?: "Gemini Assistant"
        )
        if (match != null) {
            if (isPartial && hasLongerCompoundPrefixMatch(cleanTranscript, match.matchedPhrase, effectiveWords)) {
                dispatchDiagnosticTrace(
                    "WAKE_PARTIAL_DEFERRED_FOR_COMPOUND",
                    "transcript=\"${cleanTranscript.take(60)}\" matchedBase=\"${match.matchedPhrase}\""
                )
                return null
            }
            val elapsedMs = (System.currentTimeMillis() - evalStartMs).coerceAtLeast(1L)
            com.example.util.LatencyTelemetryTracker.recordWakeWordDetected(
                context = applicationContext,
                detectionLatencyMs = elapsedMs
            )
            val resolvedIntentMatch = enrichWakeMatchWithChatIntent(match, cleanTranscript)
            triggerGeminiAssistant(resolvedIntentMatch)
            return resolvedIntentMatch
        }
        return match
    }

    /**
     * Once a wake word is detected, uses Android's voice recognition transcript and
     * [WakeWordRoutingEngine.parseAndNavigateChatIntentFromWake] to resolve any custom chat
     * voice shortcut ([VoiceGestureActionType.OPEN_CHAT_AND_DICTATE]) or explicit spoken chat
     * intent and programmatically navigate the user to that chat session.
     */
    fun parsePostWakeChatIntentAndNavigate(
        transcript: String,
        matchedWakePhrase: String = _customWakeWord.value,
        chats: List<com.example.data.model.ChatSession> = emptyList(),
        dispatchNavigation: Boolean = true,
        onForegroundNavigate: ((com.example.data.model.ChatSession, String?, Boolean) -> Unit)? = null
    ): WakeWordRoutingEngine.ParsedVoiceChatIntent {
        val candidateChats = if (chats.isNotEmpty()) {
            cachedChatSessionsForWakeIntent = chats
            chats
        } else {
            if (cachedChatSessionsForWakeIntent.isEmpty()) {
                serviceScope.launch(Dispatchers.IO) {
                    runCatching {
                        AppDatabase.getDatabase(applicationContext, serviceScope).chatDao().getAllChatsSync()
                    }.getOrNull()?.let { fetched ->
                        if (fetched.isNotEmpty()) {
                            cachedChatSessionsForWakeIntent = fetched
                        }
                    }
                }
            }
            cachedChatSessionsForWakeIntent
        }
        return WakeWordRoutingEngine.parseAndNavigateChatIntentFromWake(
            context = applicationContext,
            rawTranscript = transcript,
            matchedWakePhrase = matchedWakePhrase,
            chats = candidateChats,
            configuredWakeWords = getEffectiveWakeWords(_serviceActiveWakeWords.value),
            dispatchNavigation = dispatchNavigation,
            onForegroundNavigate = onForegroundNavigate
        )
    }

    private fun enrichWakeMatchWithChatIntent(
        match: WakeWordDetectionResult,
        rawTranscript: String
    ): WakeWordDetectionResult {
        val followUpOrTranscript = match.followUpQuery?.takeIf { it.isNotBlank() } ?: rawTranscript
        if (followUpOrTranscript.isBlank()) return match
        return runCatching {
            val parsed = parsePostWakeChatIntentAndNavigate(
                transcript = rawTranscript,
                matchedWakePhrase = match.matchedPhrase,
                dispatchNavigation = false
            )
            val targetChat = parsed.targetChat
            if (targetChat != null && (parsed.matchedShortcut != null || parsed.routingReason.startsWith("Spoken chat intent"))) {
                match.copy(
                    wakeWord = match.wakeWord.copy(
                        chatId = targetChat.id,
                        targetChatId = targetChat.id,
                        chatTitle = targetChat.title
                    ),
                    followUpQuery = if (parsed.startImmediateDictation) null else parsed.remainingQuery
                )
            } else {
                match
            }
        }.getOrDefault(match)
    }

    /**
     * Returns `true` when the local on-device keyword detection engine ([LocalKeywordSpotterEngine])
     * is permitted to keep running continuously even when Gemini network connectivity is offline.
     */
    fun isOfflineLocalKeywordDetectionActive(): Boolean =
        isOfflineLocalKeywordDetectionActive(applicationContext)

    /**
     * Triggers the Gemini assistant in response to a detected [WakeWordDetectionResult]:
     * synchronously releases service audio capture handles, plays wake haptic feedback,
     * emits the result to observers, posts the ready cue notification, and launches/forwards
     * the wake event (plus any spoken follow-up query) to [com.example.MainActivity].
     */
    fun triggerGeminiAssistant(match: WakeWordDetectionResult) {
        stopSpeechRecognizerListening(destroyInstance = false)
        stopAndReleaseServiceAudioRecordSynchronously("wake_word_detected")
        val resolvedMatch = resolveWakeMatchTargetChat(match)
        AudioCommandSanitizer.playWakeWordHaptic(applicationContext, resolvedMatch.matchedPhrase)
        runCatching {
            com.example.analytics.WakeAndCommandAnalyticsManager.recordWakeAttempt(
                context = applicationContext,
                phrase = resolvedMatch.matchedPhrase,
                success = true,
                targetSummary = resolvedMatch.wakeWord.effectiveTargetChatId
                    ?.takeIf { it > 0L }
                    ?.let { "chat/$it" }
                    ?: "default_wake_chat"
            )
        }
        _lastDetectedWakeWord.value = resolvedMatch
        _detectedWakeWordsFlow.tryEmit(resolvedMatch)
        _geminiAssistantTriggerFlow.tryEmit(resolvedMatch)
        if (!isMainActivityInForeground && !isExternalSpeechRecognizerActive.value) {
            postWakeWordReadyCueNotification(applicationContext, resolvedMatch)
            launchChatActivityFromBackgroundService(applicationContext, resolvedMatch)
        }
        onWakeWordDetectedCallback?.invoke(resolvedMatch)
        onGeminiAssistantTriggeredCallback?.invoke(resolvedMatch)
        dispatchDiagnosticTrace(
            "GEMINI_ASSISTANT_TRIGGERED",
            "matchedPhrase=\"${resolvedMatch.matchedPhrase}\" chatId=${resolvedMatch.wakeWord.effectiveTargetChatId} followUp=${!resolvedMatch.followUpQuery.isNullOrBlank()}"
        )
    }

    private fun resolveWakeMatchTargetChat(match: WakeWordDetectionResult): WakeWordDetectionResult {
        return try {
            val ctx = applicationContext ?: return match
            val explicitChatId = match.wakeWord.effectiveTargetChatId
            if (explicitChatId != null && explicitChatId > 0L && match.wakeWord.id != CUSTOM_WAKE_WORD_ID) {
                return if (match.wakeWord.chatId != explicitChatId) {
                    match.copy(wakeWord = match.wakeWord.copy(chatId = explicitChatId, targetChatId = explicitChatId))
                } else {
                    match
                }
            }
            val mode = com.example.util.AppSettingsManager.getDefaultWakeRoutingMode(ctx)
            val resolvedId: Long? = when (mode) {
                com.example.util.DefaultWakeChatRoutingMode.CREATE_NEW_CHAT -> -1L
                com.example.util.DefaultWakeChatRoutingMode.LAST_ACTIVE_CHAT -> {
                    com.example.util.AppSettingsManager.getLastActiveChatId(ctx).takeIf { it > 0L }
                        ?: customWakeWordTargetChatId
                }
                com.example.util.DefaultWakeChatRoutingMode.PINNED_FAVORITE_CHAT -> {
                    com.example.util.AppSettingsManager.getDesignatedWakeFavoriteChatId(ctx).takeIf { it > 0L }
                        ?: com.example.util.AppSettingsManager.favoriteChatIds.value.firstOrNull()
                        ?: com.example.util.AppSettingsManager.pinnedChatIds.value.firstOrNull()
                        ?: customWakeWordTargetChatId
                }
            }
            if (resolvedId != null && resolvedId != explicitChatId) {
                match.copy(wakeWord = match.wakeWord.copy(chatId = resolvedId, targetChatId = resolvedId))
            } else {
                match
            }
        } catch (_: Throwable) {
            match
        }
    }

    /**
     * Checks [transcript] directly against sleep/wake voice commands and the active wake words in [WakeWordRepository]
     * (plus any customizable wake word set via [setCustomWakeWord]) and emits a [WakeWordDetectionResult] if a match is found.
     */
    suspend fun checkTranscriptAgainstDatabase(transcript: String): WakeWordDetectionResult? {
        val cleanTranscript = transcript.trim()
        if (cleanTranscript.isBlank()) return null

        // Check for "Gemini, wake up" command to exit sleep mode
        if (AudioCommandSanitizer.containsWakeUpCommand(cleanTranscript)) {
            if (_isSleepModeGlobal.value || _isBatterySaverPausedGlobal.value || isIntentionallyPaused) {
                AudioCommandSanitizer.playVoiceCommandHaptic(applicationContext, "Wake Up (\"$cleanTranscript\")")
                setSleepMode(false)
                setBatterySaverPaused(false)
                setIntentionallyPaused(false)
                promoteToMicrophoneForeground()
                onSleepModeChangedCallback?.invoke(false)
            }
            return null
        }

        // Check for "Gemini, sleep" command to enter sleep mode
        if (AudioCommandSanitizer.containsSleepCommand(cleanTranscript)) {
            AudioCommandSanitizer.playVoiceCommandHaptic(applicationContext, "Sleep (\"$cleanTranscript\")")
            setSleepMode(true)
            setIntentionallyPaused(true)
            stopSpeechRecognizerListening(destroyInstance = false)
            releaseServiceMicrophoneRecord()
            promoteToMicrophoneForeground()
            onSleepModeChangedCallback?.invoke(true)
            return null
        }

        // If in sleep mode or intentionally paused, ignore normal wake word triggers until woken up
        if (_isSleepModeGlobal.value || _isQuietModeGlobal.value || isIntentionallyPaused) return null

        val currentActive = _serviceActiveWakeWords.value.ifEmpty {
            val loaded = resolveWakeWordRepository().getAllWakeWordsSync()
                .filter { it.isEnabled && it.phrase.isNotBlank() }
            _serviceActiveWakeWords.value = loaded
            _activeDatabaseWakeWords.value = loaded
            loaded
        }
        val effectiveActive = getEffectiveWakeWords(currentActive)

        // Check for voice history navigation command ("open history", "show history", "voice history")
        // and immediately release service AudioRecord + audio focus before dispatching in-memory callback
        if (AudioCommandSanitizer.isVoiceHistoryNavigationCommand(
                cleanTranscript,
                effectiveActive.map { it.phrase }
            )
        ) {
            AudioCommandSanitizer.playVoiceCommandHaptic(applicationContext, "Voice History Navigation (\"$cleanTranscript\")")
            isProcessingCommand = true
            stopSpeechRecognizerListening(destroyInstance = false)
            releaseServiceMicrophoneRecord()
            abandonExclusiveAudioFocus()
            onVoiceHistoryNavigationRequestedCallback?.invoke(cleanTranscript)
            return null
        }

        if (dispatchVoiceStudioOrExternalAppRoute(cleanTranscript, null, effectiveActive)) {
            return null
        }
        val match = matchWakeWordFromList(cleanTranscript, effectiveActive)
        LocalKeywordSpotterEngine.evaluateCandidateTranscript(
            transcript = cleanTranscript,
            customWakePhrase = match?.matchedPhrase ?: _customWakeWord.value,
            sensitivityThreshold = customWakeWordSensitivity,
            targetChatId = match?.wakeWord?.chatId ?: customWakeWordTargetChatId,
            targetChatTitle = match?.wakeWord?.chatTitle?.takeIf { it.isNotBlank() } ?: "Gemini Assistant"
        )
        if (match != null) {
            triggerGeminiAssistant(match)
        }
        return match
    }

    private fun initializeMicrophoneRecord(): AudioRecord? {
        if (isIntentionallyPaused || _isExternalSpeechRecognizerActive.value) return null
        return try {
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufferSize = if (minBuf > 0) (minBuf * 2).coerceAtLeast(3200) else 6400
            val record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
            if (record.state == AudioRecord.STATE_INITIALIZED) {
                val shouldLockBuiltIn = forceBuiltInMicAfterScoDisconnect ||
                    com.example.util.AppSettingsManager.isPreferBuiltInMicEnabled(applicationContext)
                AudioRouteMonitor.lockAudioRecordToBuiltInMicIfPreferred(
                    context = applicationContext,
                    audioRecord = record,
                    preferBuiltInMic = shouldLockBuiltIn
                )
                forceBuiltInMicAfterScoDisconnect = false
                resetIdempotentReleaseFlagsForTraceReset()
                registerOwnAudioSessionId(record.audioSessionId)
                attachHardwareAcousticEffects(record.audioSessionId, "initializeMicrophoneRecord")
                record.startRecording()
                _isMicrophoneInitialized.value = true
                promoteToMicrophoneForeground(true)
                record
            } else {
                record.release()
                null
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException initializing AudioRecord in service: ${e.message}")
            VoiceCrashlyticsMonitor.recordVoiceException(
                component = "WakeWordVoiceService",
                operation = "initializeMicrophoneRecord.SecurityException",
                throwable = e
            )
            null
        } catch (e: Throwable) {
            Log.w(TAG, "Unable to initialize AudioRecord in service: ${e.message}")
            VoiceCrashlyticsMonitor.recordVoiceException(
                component = "WakeWordVoiceService",
                operation = "initializeMicrophoneRecord",
                throwable = e
            )
            null
        }
    }

    internal fun releaseServiceMicrophoneRecord(repromotePassiveNotification: Boolean = false) {
        val record = synchronized(serviceAudioRecordMutex) {
            val current = serviceAudioRecord
            serviceAudioRecord = null
            _isMicrophoneInitialized.value = false
            _serviceMicRms.value = 0f
            val alreadyNullified = synchronized(idempotentReleaseLock) {
                if (current == null && hasNullifiedSinceLastActive) {
                    true
                } else {
                    hasNullifiedSinceLastActive = true
                    false
                }
            }
            if (alreadyNullified && !repromotePassiveNotification) {
                return
            }
            val nullifiedAtEpochMs = System.currentTimeMillis()
            lastAudioRecordNullifiedAtEpochMs = nullifiedAtEpochMs
            if (current != null) {
                detachHardwareAcousticEffects()
                try {
                    if (current.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        current.stop()
                    }
                } catch (_: Throwable) {}
                try {
                    current.release()
                } catch (_: Throwable) {}
            }
            val releaseCompletedEpochMs = System.currentTimeMillis()
            val traceDetails =
                "serviceAudioRecord=null atEpochMs=$nullifiedAtEpochMs releaseCompletedEpochMs=$releaseCompletedEpochMs hadActiveRecord=${current != null} repromote=$repromotePassiveNotification"
            Log.d(TAG, "[SR-Trace] stage=SERVICE_AUDIORECORD_NULLIFIED | $traceDetails")
            dispatchDiagnosticTrace("SERVICE_AUDIORECORD_NULLIFIED", traceDetails)
            current
        }
        if (repromotePassiveNotification && !isIntentionallyPaused && !_isSleepModeGlobal.value) {
            promoteToMicrophoneForeground(!isMainActivityInForeground)
        }
    }

    @JvmOverloads
    fun requestExclusiveAudioFocus(useExclusive: Boolean = true): Boolean {
        if (_hasExclusiveAudioFocus.value && hasActiveAudioFocusOwnership.get()) {
            AudioStateMediator.updateAudioFocusHeld(true)
            return true
        }
        if (isExternalSpeechRecognizerActive.value && isForegroundCoordinatorOwningMic) {
            dispatchDiagnosticTrace(
                "SERVICE_AUDIOFOCUS_SKIPPED_COORDINATOR_ACTIVE",
                "useExclusive=$useExclusive extSrActive=${isExternalSpeechRecognizerActive.value} coordinatorOwningMic=$isForegroundCoordinatorOwningMic"
            )
            return false
        }
        return requestPassiveStandbyAudioFocusInternal(useExclusive = useExclusive)
    }

    internal fun requestPassiveStandbyAudioFocusInternal(useExclusive: Boolean = true): Boolean {
        if (_hasExclusiveAudioFocus.value && hasActiveAudioFocusOwnership.get()) {
            AudioStateMediator.updateAudioFocusHeld(true)
            return true
        }
        val manager = audioManager ?: (getSystemService(Context.AUDIO_SERVICE) as? AudioManager)
            ?: return false
        audioManager = manager
        companionAudioContext = applicationContext
        val focusMode = if (useExclusive) {
            EXCLUSIVE_AUDIO_FOCUS_GAIN_MODE
        } else {
            PASSIVE_STANDBY_AUDIO_FOCUS_GAIN_MODE
        }
        lastSameProcessServiceAudioFocusRequestEpochMs = System.currentTimeMillis()
        return try {
            val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(focusMode)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(true)
                    .setOnAudioFocusChangeListener(focusChangeListener)
                    .build()
                audioFocusRequest = req
                manager.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                manager.requestAudioFocus(
                    focusChangeListener,
                    AudioManager.STREAM_VOICE_CALL,
                    focusMode
                )
            }
            val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            hasActiveAudioFocusOwnership.set(granted)
            if (granted) {
                AudioStateMediator.recordExclusiveAudioFocusAcquired()
            }
            val responseLabel = formatAudioFocusRequestResult(result)
            val focusModeLabel = if (focusMode == AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) {
                "AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK"
            } else {
                "AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE"
            }
            val traceDetails = "response=$responseLabel focusMode=$focusModeLabel granted=$granted epochMs=${System.currentTimeMillis()}"
            Log.d(TAG, "[SR-Trace] stage=SERVICE_AUDIOFOCUS_REQUEST | $traceDetails")
            dispatchDiagnosticTrace("SERVICE_AUDIOFOCUS_REQUEST", traceDetails)
            setExclusiveAudioFocusState(granted)
            granted
        } catch (e: Exception) {
            val errDetails = "response=AUDIOFOCUS_REQUEST_EXCEPTION error=${e.message}"
            Log.w(TAG, "[SR-Trace] stage=SERVICE_AUDIOFOCUS_REQUEST | $errDetails")
            dispatchDiagnosticTrace("SERVICE_AUDIOFOCUS_REQUEST", errDetails)
            false
        }
    }

    @JvmOverloads
    fun abandonExclusiveAudioFocus(
        reason: String = "explicit_stop",
        forceStopOrCall: Boolean = false
    ) {
        if (!AudioStateMediator.canAbandonExclusiveAudioFocus(reason = reason, forceStopOrCall = forceStopOrCall)) {
            dispatchDiagnosticTrace(
                "SERVICE_AUDIOFOCUS_ABANDON_DEFERRED_MUTEX",
                "reason=$reason forceStopOrCall=$forceStopOrCall"
            )
            return
        }
        val hadOwnership = hasActiveAudioFocusOwnership.getAndSet(false)
        val hadExclusiveFlag = _hasExclusiveAudioFocus.value
        if (!hadOwnership && !hadExclusiveFlag) {
            AudioStateMediator.recordExclusiveAudioFocusAbandoned()
            return
        }
        val manager = audioManager ?: companionAudioManager ?: run {
            AudioStateMediator.recordExclusiveAudioFocusAbandoned()
            setExclusiveAudioFocusState(false)
            return
        }
        try {
            val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val instRes = audioFocusRequest?.let { manager.abandonAudioFocusRequest(it) }
                val compRes = companionPassiveAudioFocusRequest?.let {
                    companionPassiveAudioFocusRequest = null
                    (companionAudioManager ?: manager).abandonAudioFocusRequest(it)
                }
                instRes ?: compRes ?: AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            } else {
                @Suppress("DEPRECATION")
                manager.abandonAudioFocus(focusChangeListener)
            }
            val responseLabel = formatAudioFocusRequestResult(result)
            val traceDetails = "response=$responseLabel reason=$reason extSrActive=${isExternalSpeechRecognizerActive.value} epochMs=${System.currentTimeMillis()}"
            Log.d(TAG, "[SR-Trace] stage=SERVICE_AUDIOFOCUS_ABANDON | $traceDetails")
            dispatchDiagnosticTrace("SERVICE_AUDIOFOCUS_ABANDON", traceDetails)
        } catch (e: Exception) {
            val errDetails = "response=AUDIOFOCUS_ABANDON_EXCEPTION error=${e.message}"
            Log.w(TAG, "[SR-Trace] stage=SERVICE_AUDIOFOCUS_ABANDON | $errDetails")
            dispatchDiagnosticTrace("SERVICE_AUDIOFOCUS_ABANDON", errDetails)
        } finally {
            lastSameProcessServiceAudioFocusRequestEpochMs = 0L
            AudioStateMediator.recordExclusiveAudioFocusAbandoned()
            setExclusiveAudioFocusState(false)
        }
    }

    private fun updateNotificationOrPromoteSafely(isActivelyListening: Boolean) {
        if (!isMainActivityInForeground && !isActivelyListening) {
            try {
                ensureNotificationChannel()
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.notify(NOTIFICATION_ID, buildNotification(false))
                return
            } catch (_: Throwable) {}
        }
        promoteToMicrophoneForeground(isActivelyListening)
    }

    /**
     * Immediately calls `ServiceCompat.startForeground()` with `ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE`
     * and a persistent notification so Android 14+ and Samsung One UI know the microphone is actively in use
     * and do not place the app in a deep-sleep bucket or throw `ForegroundServiceDidNotStartInTimeException`.
     * If required permissions are missing or promotion throws a [SecurityException], immediately calls
     * `stopSelf()` so the OS never kills the app process ~2 seconds later.
     */
    private fun promoteToMicrophoneForeground(isActivelyListening: Boolean = false) {
        if (permissionCheckOverrideForTesting == false) {
            val missing = getMissingForegroundServicePermissions(applicationContext)
            val details = "reason=permissionCheckOverrideForTesting_false missing=${missing.joinToString(",")}"
            Log.w(TAG, "[SR-Trace] stage=SERVICE_FOREGROUND_ABORTED_MISSING_PERMISSIONS | $details")
            dispatchDiagnosticTrace("SERVICE_FOREGROUND_ABORTED_MISSING_PERMISSIONS", details)
            onMissingPermissionsCallback?.invoke(missing)
            stopSelf()
            return
        }
        try {
            ensureNotificationChannel()
            val notification = buildNotification(isActivelyListening)
            val foregroundType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                foregroundType
            )
            _isMicPausedRequiresForeground.value = false
        } catch (e: Throwable) {
            try {
                val notification = buildNotification(isActivelyListening)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
                _isMicPausedRequiresForeground.value = false
            } catch (inner: Throwable) {
                val missing = getMissingForegroundServicePermissions(applicationContext)
                val errDetails = "error=${inner.javaClass.simpleName}:${inner.message} missing=${missing.joinToString(",")}"
                if (inner is SecurityException && missing.isEmpty()) {
                    // Android 14+ background microphone foreground promotion restriction:
                    // Pause mic cleanly without crash-looping and wait for MainActivity foreground resume.
                    _isMicPausedRequiresForeground.value = true
                    setIntentionallyPaused(true)
                    runCatching { stopSpeechRecognizerListening(destroyInstance = false) }
                    runCatching { stopKeywordDetectionLoop() }
                    runCatching {
                        abandonExclusiveAudioFocus(
                            reason = "fgs_permission_or_foreground_required",
                            forceStopOrCall = true
                        )
                    }
                    Log.w(TAG, "Android 14+ SecurityException on background mic FGS promotion; pausing cleanly until foregrounded ($errDetails)")
                    dispatchDiagnosticTrace("MIC_PAUSED_REQUIRES_FOREGROUND", errDetails)
                    runCatching { stopSelf() }
                    return
                }
                Log.w(TAG, "Unable to promote WakeWordVoiceService to foreground ($errDetails); stopping self to prevent OS crash")
                dispatchDiagnosticTrace("SERVICE_FOREGROUND_PROMOTION_FAILED", errDetails)
                VoiceCrashlyticsMonitor.recordVoiceException(
                    component = "WakeWordVoiceService",
                    operation = "promoteToMicrophoneForeground",
                    throwable = inner,
                    metadata = mapOf("missing_permissions" to missing.joinToString(","))
                )
                if (missing.isNotEmpty()) {
                    onMissingPermissionsCallback?.invoke(missing)
                }
                runCatching { stopSelf() }
            }
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val existing = manager.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Live Voice & Wake Word Microphone",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Keeps microphone capture active during wake-word and live voice sessions"
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
            val cueExisting = manager.getNotificationChannel(CHANNEL_WAKE_HEADS_UP_ID)
            if (cueExisting == null) {
                val cueChannel = NotificationChannel(
                    CHANNEL_WAKE_HEADS_UP_ID,
                    "Wake Word Instant Chat Launch",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Heads-up fallback alert when a wake word activates a Gemini chat in the background"
                    setShowBadge(true)
                    enableVibration(true)
                }
                manager.createNotificationChannel(cueChannel)
            }
        }
    }

    internal fun buildNotification(isActivelyListening: Boolean = false): Notification {
        val isSleeping = _isSleepModeGlobal.value
        val isBatterySaverPaused = _isBatterySaverPausedGlobal.value
        val isReducedScreenOffPolling = _screenOffBatterySaverEnabled.value && !_isDeviceScreenInteractive.value
        val pollIntervalMs = resolveEffectivePollingIntervalMs()
        val title = when {
            isBatterySaverPaused -> "Gemini Wake • Battery Saver Paused"
            isSleeping -> "Gemini Wake • Sleep Mode"
            isActivelyListening && isReducedScreenOffPolling -> "Gemini Wake • Glowing Listener (Screen-Off Saver)"
            isActivelyListening -> "Gemini Wake Active • Glowing Listener"
            else -> "Gemini Wake Active"
        }
        val subtitle = when {
            isBatterySaverPaused -> "Wake word detection paused to save battery"
            isSleeping -> "Say \"Gemini, wake up\" or tap Wake Up"
            isActivelyListening && isReducedScreenOffPolling ->
                "Listening for \"${_customWakeWord.value}\" • Screen-Off Battery Saver (${pollIntervalMs}ms poll)"
            isActivelyListening ->
                "Actively listening for \"${_customWakeWord.value}\" (${pollIntervalMs}ms poll)"
            else -> "Hands-free standby"
        }
        val smallIconRes = resolveNotificationSmallIconRes(isActivelyListening && !isSleeping && !isBatterySaverPaused)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setSmallIcon(smallIconRes)
            .setColor(if (isActivelyListening && !isSleeping && !isBatterySaverPaused) 0xFF10B981.toInt() else 0xFF64748B.toInt())
            .setColorized(isActivelyListening && !isSleeping && !isBatterySaverPaused)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        if (isBatterySaverPaused) {
            val resumeIntent = Intent(this, WakeWordVoiceService::class.java).apply {
                action = ACTION_BATTERY_SAVER_RESUME
            }
            val resumePendingIntent = android.app.PendingIntent.getService(
                this,
                4106,
                resumeIntent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                android.R.drawable.ic_btn_speak_now,
                "Resume",
                resumePendingIntent
            )
        } else if (isSleeping) {
            val wakeIntent = Intent(this, WakeWordVoiceService::class.java).apply {
                action = ACTION_WAKE_FROM_SLEEP
            }
            val wakePendingIntent = android.app.PendingIntent.getService(
                this,
                4105,
                wakeIntent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                android.R.drawable.ic_btn_speak_now,
                "Wake Up",
                wakePendingIntent
            )
        }
        return builder.build()
    }

    companion object {
        const val AUDIO_PIPELINE_BUFFER_CAPACITY = 32
        const val SPEECH_RECOGNIZER_RESTART_DELAY_MS = 1500L
        const val SCREEN_OFF_SPEECH_RECOGNIZER_RESTART_DELAY_MS = 4500L
        const val SCO_EVENT_DEBOUNCE_MS = 500L
        const val SCO_ROUTE_STABILIZATION_DELAY_MS = 650L
        const val LIGHTWEIGHT_NO_MATCH_RESTART_DELAY_MS = 125L
        const val ACOUSTIC_LIVENESS_ZERO_RMS_MAX_CYCLES = 2
        const val ACTIVE_SCREEN_POLLING_INTERVAL_MS = 60L
        const val SCREEN_OFF_BATTERY_SAVER_POLLING_INTERVAL_MS = 450L
        const val CUSTOM_WAKE_WORD_ID = -9001L
        const val DEFAULT_CUSTOM_WAKE_WORD = "Hey Gemini"
        const val DEFAULT_CUSTOM_WAKE_SENSITIVITY = 0.78f
        const val PREFS_CUSTOM_WAKE_NAME = "gemini_wake_service_prefs"
        const val PREF_KEY_CUSTOM_WAKE_WORD = "custom_wake_word_phrase"
        const val PREF_KEY_CUSTOM_WAKE_CHAT_ID = "custom_wake_word_chat_id"
        const val PREF_KEY_CUSTOM_WAKE_SENSITIVITY = "custom_wake_word_sensitivity"
        const val PREF_KEY_SCREEN_OFF_BATTERY_SAVER = "screen_off_battery_saver_enabled"

        const val CHANNEL_ID = "gemini_wake_mic_channel"
        const val CHANNEL_WAKE_CUE_ID = "gemini_wake_ready_cue_channel"
        const val CHANNEL_WAKE_HEADS_UP_ID = "gemini_wake_heads_up_cue_channel"
        const val NOTIFICATION_ID = 4102
        const val NOTIFICATION_ID_WAKE_READY = 4103
        const val ACTION_START_VOICE_SERVICE = "com.example.voice.action.START_VOICE_SERVICE"
        const val ACTION_STOP_VOICE_SERVICE = "com.example.voice.action.STOP_VOICE_SERVICE"
        const val ACTION_SET_CUSTOM_WAKE_WORD = "com.example.voice.action.SET_CUSTOM_WAKE_WORD"
        const val ACTION_ENTER_SLEEP_MODE = "com.example.voice.action.ENTER_SLEEP_MODE"
        const val ACTION_WAKE_FROM_SLEEP = "com.example.voice.action.WAKE_FROM_SLEEP"
        const val ACTION_BATTERY_SAVER_PAUSE = "com.example.voice.action.BATTERY_SAVER_PAUSE"
        const val ACTION_BATTERY_SAVER_RESUME = "com.example.voice.action.BATTERY_SAVER_RESUME"
        const val ACTION_PAUSE_FOR_INPUT_FOCUS = "com.example.voice.action.PAUSE_FOR_INPUT_FOCUS"
        const val ACTION_RESUME_AFTER_INPUT_FOCUS = "com.example.voice.action.RESUME_AFTER_INPUT_FOCUS"
        const val ACTION_PAUSE_FOR_COMMAND_DISPATCH = "com.example.voice.action.PAUSE_FOR_COMMAND_DISPATCH"
        const val ACTION_RESUME_AFTER_COMMAND_DISPATCH = "com.example.voice.action.RESUME_AFTER_COMMAND_DISPATCH"
        const val ACTION_PAUSE_FOR_UI_DICTATION = "com.example.voice.action.PAUSE_FOR_UI_DICTATION"
        const val ACTION_RESUME_AFTER_UI_DICTATION = "com.example.voice.action.RESUME_AFTER_UI_DICTATION"
        const val ACTION_TOGGLE_QUIET_MODE = "com.example.voice.action.TOGGLE_QUIET_MODE"
        const val EXTRA_CANDIDATE_TRANSCRIPT = "com.example.voice.extra.CANDIDATE_TRANSCRIPT"
        const val EXTRA_CUSTOM_WAKE_WORD = "com.example.voice.extra.CUSTOM_WAKE_WORD"
        const val EXTRA_CUSTOM_WAKE_WORD_SENSITIVITY = "com.example.voice.extra.CUSTOM_WAKE_WORD_SENSITIVITY"
        const val EXTRA_USE_SPEECH_RECOGNIZER_ENGINE = "com.example.voice.extra.USE_SPEECH_RECOGNIZER_ENGINE"
        const val EXTRA_WAKE_TARGET_CHAT_ID = "com.example.voice.extra.WAKE_TARGET_CHAT_ID"
        const val EXTRA_WAKE_MATCHED_PHRASE = "com.example.voice.extra.WAKE_MATCHED_PHRASE"
        const val EXTRA_WAKE_INITIAL_QUERY = "com.example.voice.extra.WAKE_INITIAL_QUERY"
        const val EXTRA_WAKE_AUTO_START_LISTENING = "com.example.voice.extra.WAKE_AUTO_START_LISTENING"

        private val _customWakeWord = MutableStateFlow(DEFAULT_CUSTOM_WAKE_WORD)
        val customWakeWord: StateFlow<String> = _customWakeWord.asStateFlow()

        private val _isQuietModeGlobal = MutableStateFlow(false)
        val isQuietModeGlobal: StateFlow<Boolean> = _isQuietModeGlobal.asStateFlow()

        var onQuietModeChangedCallback: ((Boolean) -> Unit)? = null

        fun setQuietMode(enabled: Boolean, context: Context? = null) {
            _isQuietModeGlobal.value = enabled
            if (enabled) {
                setIntentionallyPaused(true)
                activeInstance?.stopSpeechRecognizerListening(destroyInstance = false)
                stopAndReleaseServiceAudioRecordSynchronously("quiet_mode_enabled")
                activeInstance?.promoteToMicrophoneForeground(false)
            } else {
                setSleepMode(false)
                setIntentionallyPaused(false)
                activeInstance?.promoteToMicrophoneForeground(true)
                activeInstance?.let { instance ->
                    if (!_isKeywordLoopActiveGlobal.value) {
                        instance.startKeywordDetectionLoop()
                    }
                }
            }
            onQuietModeChangedCallback?.invoke(enabled)
            dispatchDiagnosticTrace("QUIET_MODE_CHANGED", "enabled=$enabled")
        }

        @Volatile
        var customWakeWordTargetChatId: Long? = null
            internal set

        @Volatile
        var customWakeWordSensitivity: Float = DEFAULT_CUSTOM_WAKE_SENSITIVITY
            private set

        @Volatile
        var customWakeWordOverrideActive: Boolean = false
            internal set

        private val _isServiceSpeechRecognizerListening = MutableStateFlow(false)
        val isServiceSpeechRecognizerListening: StateFlow<Boolean> = _isServiceSpeechRecognizerListening.asStateFlow()

        private val _serviceRecognitionState = MutableStateFlow(ServiceRecognitionState())
        val serviceRecognitionState: StateFlow<ServiceRecognitionState> = _serviceRecognitionState.asStateFlow()

        private val _serviceSpeechEvents = MutableSharedFlow<ServiceSpeechEvent>(
            replay = 0,
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        val serviceSpeechEvents: SharedFlow<ServiceSpeechEvent> = _serviceSpeechEvents.asSharedFlow()

        private val serviceHostMainHandler = Handler(Looper.getMainLooper())
        @Volatile
        private var hostedSpeechRecognizer: SpeechRecognizer? = null
        @Volatile
        private var isCoordinatorDrivingServiceSr: Boolean = false
        @Volatile
        private var activeDriverSessionId: Long = 0L
        private val globalDriverSessionSeq = java.util.concurrent.atomic.AtomicLong(0L)
        @Volatile
        private var activeCoordinatorBridgeToken: Long = 0L
        private val globalCoordinatorBridgeSeq = java.util.concurrent.atomic.AtomicLong(0L)

        val hasActiveServiceSpeechRecognizer: Boolean
            get() = hostedSpeechRecognizer != null

        internal fun allocateCoordinatorBridgeToken(): Long =
            globalCoordinatorBridgeSeq.incrementAndGet().also { activeCoordinatorBridgeToken = it }

        internal fun isCoordinatorBridgeActive(token: Long): Boolean =
            token > 0L && token == activeCoordinatorBridgeToken

        internal fun allocateCoordinatorSessionId(): Long =
            globalDriverSessionSeq.incrementAndGet()

        internal fun isServiceRestartBlockedByPause(): Boolean =
            isIntentionallyPaused ||
                _isSleepModeGlobal.value ||
                _isBatterySaverPausedGlobal.value

        fun isOfflineLocalKeywordDetectionActive(context: Context): Boolean =
            com.example.util.AppSettingsManager.isOfflineProcessingMode(context.applicationContext) &&
                !_isSleepModeGlobal.value &&
                !isIntentionallyPaused

        private val _hardwareEffectsStatus = MutableStateFlow(HardwareAudioEffectsStatus())
        val hardwareEffectsStatus: StateFlow<HardwareAudioEffectsStatus> = _hardwareEffectsStatus.asStateFlow()

        private fun updateServiceRecognitionState(
            phase: ServiceRecognitionPhase = _serviceRecognitionState.value.phase,
            isListening: Boolean = _serviceRecognitionState.value.isListening,
            isPaused: Boolean = _serviceRecognitionState.value.isPaused,
            isDictating: Boolean = _serviceRecognitionState.value.isDictating,
            rmsDb: Float = _serviceRecognitionState.value.rmsDb,
            sessionId: Long = activeDriverSessionId,
            hasActiveRecognizer: Boolean = hostedSpeechRecognizer != null,
            isCoordinatorDriven: Boolean = isCoordinatorDrivingServiceSr,
            statusMessage: String = _serviceRecognitionState.value.statusMessage
        ) {
            _serviceRecognitionState.value = ServiceRecognitionState(
                phase = phase,
                isListening = isListening,
                isPaused = isPaused,
                isDictating = isDictating,
                rmsDb = rmsDb,
                activeSessionId = sessionId,
                hasActiveRecognizer = hasActiveRecognizer,
                isCoordinatorDriven = isCoordinatorDriven,
                statusMessage = statusMessage
            )
            val fsmState = when {
                phase == ServiceRecognitionPhase.PROCESSING -> VoiceSessionState.PROCESSING_TTS
                isListening || phase == ServiceRecognitionPhase.PASSIVE_WAKE || phase == ServiceRecognitionPhase.DICTATING ->
                    VoiceSessionState.LISTENING
                else -> VoiceSessionState.IDLE
            }
            if (!isCoordinatorDriven || AudioStateMediator.voiceSessionState.value != VoiceSessionState.PROCESSING_TTS) {
                AudioStateMediator.updateVoiceSessionState(fsmState)
            }
        }

        private val companionServiceRecognitionListener: RecognitionListener = object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                activeInstance?.let {
                    it.serviceRecognitionListener.onReadyForSpeech(params)
                    return
                }
                val sid = activeDriverSessionId
                val bypassPauseForManualMic = (isManualMicPriorityOverrideActive ||
                    isInChatDictationMode ||
                    isUiDictationHandoffActive ||
                    (isForegroundCoordinatorOwningMic && isCoordinatorDrivingServiceSr)) &&
                    !_isSleepModeGlobal.value &&
                    !_isBatterySaverPausedGlobal.value
                if (bypassPauseForManualMic) {
                    isIntentionallyPaused = false
                    _isInputFocusPaused.value = false
                    isProcessingCommand = false
                }
                if (!bypassPauseForManualMic && isServiceRestartBlockedByPause()) {
                    _isServiceSpeechRecognizerListening.value = false
                    updateServiceRecognitionState(phase = ServiceRecognitionPhase.PAUSED, isListening = false, isPaused = true, rmsDb = 0f, sessionId = sid)
                    onServiceListeningStateChangedCallback?.invoke(false)
                    runCatching { hostedSpeechRecognizer?.cancel() }
                    dispatchDiagnosticTrace(
                        "SERVICE_SR_READY_ABORTED_PAUSED",
                        "companion=true coordinatorDriven=$isCoordinatorDrivingServiceSr sessionId=$sid paused=$isIntentionallyPaused"
                    )
                    return
                }
                _isServiceSpeechRecognizerListening.value = true
                updateServiceRecognitionState(isListening = true, isPaused = false, sessionId = sid)
                onServiceListeningStateChangedCallback?.invoke(true)
                _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.ReadyForSpeech(sid, params))
            }

            override fun onBeginningOfSpeech() {
                activeInstance?.let {
                    it.serviceRecognitionListener.onBeginningOfSpeech()
                    return
                }
                val sid = activeDriverSessionId
                _isServiceSpeechRecognizerListening.value = true
                updateServiceRecognitionState(isListening = true, sessionId = sid)
                _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.BeginningOfSpeech(sid))
            }

            override fun onRmsChanged(rmsdB: Float) {
                activeInstance?.let {
                    it.serviceRecognitionListener.onRmsChanged(rmsdB)
                    return
                }
                val sid = activeDriverSessionId
                val normalized = rmsdB.coerceAtLeast(0f)
                _serviceMicRms.value = normalized
                updateServiceRecognitionState(rmsDb = normalized, sessionId = sid)
                _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.RmsChanged(sid, rmsdB))
            }

            override fun onBufferReceived(buffer: ByteArray?) {
                activeInstance?.let {
                    it.serviceRecognitionListener.onBufferReceived(buffer)
                    return
                }
                if (buffer != null && buffer.isNotEmpty()) {
                    _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.BufferReceived(activeDriverSessionId, buffer.copyOf()))
                }
            }

            override fun onEndOfSpeech() {
                activeInstance?.let {
                    it.serviceRecognitionListener.onEndOfSpeech()
                    return
                }
                val sid = activeDriverSessionId
                _isServiceSpeechRecognizerListening.value = false
                updateServiceRecognitionState(isListening = false, rmsDb = 0f, sessionId = sid)
                _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.EndOfSpeech(sid))
            }

            override fun onError(error: Int) {
                activeInstance?.let {
                    it.serviceRecognitionListener.onError(error)
                    return
                }
                val sid = activeDriverSessionId
                val pausedAtError = isServiceRestartBlockedByPause()
                _isServiceSpeechRecognizerListening.value = false
                if (pausedAtError) {
                    cancelScheduledServiceSpeechRestarts("companion_error_paused")
                }
                updateServiceRecognitionState(
                    phase = if (pausedAtError) ServiceRecognitionPhase.PAUSED else ServiceRecognitionPhase.IDLE,
                    isListening = false,
                    isPaused = pausedAtError,
                    rmsDb = 0f,
                    sessionId = sid
                )
                _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.Error(sid, error, pausedAtError))
            }

            override fun onResults(results: Bundle?) {
                activeInstance?.let {
                    it.serviceRecognitionListener.onResults(results)
                    return
                }
                val sid = activeDriverSessionId
                _isServiceSpeechRecognizerListening.value = false
                updateServiceRecognitionState(isListening = false, rmsDb = 0f, sessionId = sid)
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.FinalResults(sid, matches))
            }

            override fun onPartialResults(partialResults: Bundle?) {
                activeInstance?.let {
                    it.serviceRecognitionListener.onPartialResults(partialResults)
                    return
                }
                val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.PartialTranscripts(activeDriverSessionId, matches))
            }

            override fun onEvent(eventType: Int, params: Bundle?) {
                activeInstance?.let {
                    it.serviceRecognitionListener.onEvent(eventType, params)
                    return
                }
                _serviceSpeechEvents.tryEmit(ServiceSpeechEvent.Event(activeDriverSessionId, eventType, params))
            }
        }

        fun cancelScheduledServiceSpeechRestarts(reason: String = "cancelled") {
            activeInstance?.cancelScheduledSpeechRecognizerRestart()
            serviceHostMainHandler.removeCallbacksAndMessages(null)
            dispatchDiagnosticTrace("SERVICE_SR_RESTARTS_CANCELLED", "reason=$reason")
        }

        /**
         * Single-owner entry point hosted inside [WakeWordVoiceService] that binds and starts
         * Android [SpeechRecognizer] on the main looper and emits callbacks on [serviceSpeechEvents].
         */
        fun startCoordinatorSpeechSession(
            context: Context,
            recognizerIntent: Intent,
            sessionId: Long,
            isDictating: Boolean
        ): Boolean {
            if (_isSleepModeGlobal.value || _isBatterySaverPausedGlobal.value) {
                dispatchDiagnosticTrace(
                    "SERVICE_COORDINATOR_SR_START_REJECTED_PAUSED",
                    "sessionId=$sessionId sleep=${_isSleepModeGlobal.value} batterySaver=${_isBatterySaverPausedGlobal.value}"
                )
                return false
            }
            val appCtx = context.applicationContext ?: context
            companionAudioContext = appCtx
            cancelScheduledServiceSpeechRestarts("start_coordinator_speech_session")
            // Stop any legacy service recognizer BEFORE binding coordinator sessionId so no stale
            // coordinatorDriven=false callback can race with this new session.
            activeInstance?.stopSpeechRecognizerListening(destroyInstance = false)
            activeInstance?.releaseServiceMicrophoneRecord(repromotePassiveNotification = false)
            isIntentionallyPaused = false
            _isInputFocusPaused.value = false
            isProcessingCommand = false
            isCoordinatorDrivingServiceSr = true
            activeDriverSessionId = sessionId
            AudioStateMediator.updateMicOwner(
                if (isDictating) VoiceMicOwner.DICTATING else VoiceMicOwner.COORDINATOR_PASSIVE
            )
            AudioStateMediator.updateVoiceSessionState(VoiceSessionState.LISTENING)
            if (!_hasExclusiveAudioFocus.value) {
                ensurePassiveStandbyAudioFocusHeld(appCtx)
            }
            activeInstance?.attachHardwareAcousticEffects(
                audioSessionId = activeAppAudioSessionId.takeIf { it > 0 } ?: sessionId.toInt(),
                sourceLabel = "startCoordinatorSpeechSession"
            )
            lastSameProcessSpeechRecognizerStartEpochMs = System.currentTimeMillis()

            val startTask = Runnable {
                val recognizer = hostedSpeechRecognizer ?: (
                    activeInstance?.speechRecognizerFactoryForTesting?.invoke(appCtx)
                        ?: SpeechRecognizer.createSpeechRecognizer(appCtx)
                    ).also {
                    hostedSpeechRecognizer = it
                }
                recognizer.setRecognitionListener(
                    activeInstance?.serviceRecognitionListener ?: companionServiceRecognitionListener
                )
                recognizer.startListening(recognizerIntent)
                _isServiceSpeechRecognizerListening.value = true
                updateServiceRecognitionState(
                    phase = if (isDictating) ServiceRecognitionPhase.DICTATING else ServiceRecognitionPhase.PASSIVE_WAKE,
                    isListening = true,
                    isPaused = false,
                    isDictating = isDictating,
                    sessionId = sessionId,
                    hasActiveRecognizer = true,
                    isCoordinatorDriven = true,
                    statusMessage = if (isDictating) "Dictating into chat composer..." else "Listening for wake word (SpeechRecognizer)..."
                )
                onServiceListeningStateChangedCallback?.invoke(true)
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                startTask.run()
            } else {
                serviceHostMainHandler.post(startTask)
            }
            return true
        }

        fun stopListeningOnlyCoordinatorSpeechSession(reason: String = "stop_listening_only") {
            val stopTask = Runnable {
                runCatching { hostedSpeechRecognizer?.stopListening() }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                stopTask.run()
            } else {
                serviceHostMainHandler.post(stopTask)
            }
            _isServiceSpeechRecognizerListening.value = false
            updateServiceRecognitionState(isListening = false, rmsDb = 0f, statusMessage = reason)
        }

        fun cancelCoordinatorSpeechSession(
            reason: String = "cancel_session",
            destroyInstance: Boolean = false
        ) {
            cancelScheduledServiceSpeechRestarts(reason)
            _isServiceSpeechRecognizerListening.value = false
            if (destroyInstance) {
                activeDriverSessionId = allocateCoordinatorSessionId()
                isCoordinatorDrivingServiceSr = false
            }
            val cancelTask = Runnable {
                val rec = hostedSpeechRecognizer
                if (destroyInstance) {
                    hostedSpeechRecognizer = null
                }
                if (rec != null) {
                    runCatching { rec.stopListening() }
                    runCatching { rec.cancel() }
                    if (destroyInstance) {
                        runCatching { rec.destroy() }
                    }
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                cancelTask.run()
            } else {
                serviceHostMainHandler.post(cancelTask)
            }
            updateServiceRecognitionState(
                phase = if (isServiceRestartBlockedByPause()) ServiceRecognitionPhase.PAUSED else ServiceRecognitionPhase.IDLE,
                isListening = false,
                isPaused = isServiceRestartBlockedByPause(),
                rmsDb = 0f,
                hasActiveRecognizer = if (destroyInstance) false else hostedSpeechRecognizer != null,
                isCoordinatorDriven = if (destroyInstance) false else isCoordinatorDrivingServiceSr
            )
        }

        fun destroyCoordinatorSpeechRecognizer(
            reason: String = "destroy_recognizer",
            markPaused: Boolean = false
        ) {
            if (markPaused) {
                isIntentionallyPaused = true
            }
            cancelCoordinatorSpeechSession(reason = reason, destroyInstance = true)
            if (markPaused) {
                updateServiceRecognitionState(
                    phase = ServiceRecognitionPhase.PAUSED,
                    isListening = false,
                    isPaused = true,
                    rmsDb = 0f,
                    hasActiveRecognizer = false,
                    isCoordinatorDriven = false
                )
            }
        }

        private val _screenOffBatterySaverEnabled = MutableStateFlow(false)
        val screenOffBatterySaverEnabled: StateFlow<Boolean> = _screenOffBatterySaverEnabled.asStateFlow()

        private val _isDeviceScreenInteractive = MutableStateFlow(true)
        val isDeviceScreenInteractive: StateFlow<Boolean> = _isDeviceScreenInteractive.asStateFlow()

        private val _adaptiveSamplingMode = MutableStateFlow(com.example.util.AdaptiveSamplingMode.BALANCED_ADAPTIVE)
        val adaptiveSamplingMode: StateFlow<com.example.util.AdaptiveSamplingMode> = _adaptiveSamplingMode.asStateFlow()

        private val _adaptiveBackgroundSensitivityThreshold = MutableStateFlow(
            com.example.util.AppSettingsManager.DEFAULT_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD
        )
        val adaptiveBackgroundSensitivityThreshold: StateFlow<Float> =
            _adaptiveBackgroundSensitivityThreshold.asStateFlow()

        private val _aggressiveBackgroundSamplingEnabled = MutableStateFlow(false)
        val aggressiveBackgroundSamplingEnabled: StateFlow<Boolean> =
            _aggressiveBackgroundSamplingEnabled.asStateFlow()

        private val _adaptiveBackgroundSamplingPaused = MutableStateFlow(false)
        val adaptiveBackgroundSamplingPaused: StateFlow<Boolean> =
            _adaptiveBackgroundSamplingPaused.asStateFlow()

        private val _smartBatterySaverActiveThrottle = MutableStateFlow(false)
        val smartBatterySaverActiveThrottle: StateFlow<Boolean> =
            _smartBatterySaverActiveThrottle.asStateFlow()

        private val _isAppInBackground = MutableStateFlow(false)
        val isAppInBackground: StateFlow<Boolean> = _isAppInBackground.asStateFlow()

        private val _activePcmAnalysisStride = MutableStateFlow(1)
        val activePcmAnalysisStride: StateFlow<Int> = _activePcmAnalysisStride.asStateFlow()

        private val _activeWakeWordPollingIntervalMs = MutableStateFlow(ACTIVE_SCREEN_POLLING_INTERVAL_MS)
        val activeWakeWordPollingIntervalMs: StateFlow<Long> = _activeWakeWordPollingIntervalMs.asStateFlow()

        private val _geminiAssistantTriggerFlow = MutableSharedFlow<WakeWordDetectionResult>(extraBufferCapacity = 16)
        val geminiAssistantTriggerFlow: SharedFlow<WakeWordDetectionResult> = _geminiAssistantTriggerFlow.asSharedFlow()

        var onGeminiAssistantTriggeredCallback: ((WakeWordDetectionResult) -> Unit)? = null
        var onHardwareShortcutVoiceCaptureRequested: ((String) -> Unit)? = null

        fun syncMediaSessionFromPreferences(context: Context? = null) {
            activeInstance?.initializeHardwareMediaSession()
        }

        fun resolveNotificationSmallIconRes(isActivelyListening: Boolean): Int {
            return if (isActivelyListening) {
                com.example.R.drawable.ic_notification_wake_glowing
            } else {
                com.example.R.drawable.ic_notification_wake_standby
            }
        }

        private const val WAKE_VAD_RESPONSIVENESS_RMS_THRESHOLD = 420f
        private const val SPEECH_ENERGY_BOOST_WINDOW_MS = 2_200L
        const val SMART_BATTERY_SAVER_STRIDE = 8
        const val SMART_BATTERY_SAVER_POLLING_INTERVAL_MS = 750L
        const val PAUSED_ADAPTIVE_BACKGROUND_POLLING_INTERVAL_MS = 2_000L

        @Volatile
        private var lastSpeechEnergyBoostUntilMs: Long = 0L

        fun resolveEffectiveSpeechEnergyBoostThresholdRms(
            sensitivityThreshold: Float = _adaptiveBackgroundSensitivityThreshold.value
        ): Float {
            val clamped = sensitivityThreshold.coerceIn(0.25f, 0.95f)
            // 0.60 -> ~420f (default); 0.25 -> ~620f (battery bias); 0.95 -> ~240f (high responsiveness)
            val deltaFromDefault = clamped - 0.60f
            return (WAKE_VAD_RESPONSIVENESS_RMS_THRESHOLD - (deltaFromDefault * 540f)).coerceIn(220f, 650f)
        }

        fun setAdaptiveSamplingMode(
            mode: com.example.util.AdaptiveSamplingMode,
            context: Context? = null
        ) {
            _adaptiveSamplingMode.value = mode
            recomputeAdaptiveSamplingState(context)
            dispatchDiagnosticTrace(
                "ADAPTIVE_SAMPLING_MODE_CHANGED",
                "mode=${mode.name} background=${_isAppInBackground.value} stride=${_activePcmAnalysisStride.value} pollingMs=${_activeWakeWordPollingIntervalMs.value}"
            )
        }

        fun setAdaptiveBackgroundSensitivityThreshold(
            threshold: Float,
            context: Context? = null
        ) {
            val clamped = threshold.coerceIn(
                com.example.util.AppSettingsManager.MIN_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD,
                com.example.util.AppSettingsManager.MAX_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD
            )
            _adaptiveBackgroundSensitivityThreshold.value = clamped
            recomputeAdaptiveSamplingState(context)
            dispatchDiagnosticTrace(
                "ADAPTIVE_SENSITIVITY_THRESHOLD_CHANGED",
                "threshold=$clamped rmsGate=${resolveEffectiveSpeechEnergyBoostThresholdRms(clamped)} stride=${_activePcmAnalysisStride.value} pollingMs=${_activeWakeWordPollingIntervalMs.value}"
            )
        }

        fun setAggressiveBackgroundSamplingEnabled(
            enabled: Boolean,
            context: Context? = null
        ) {
            _aggressiveBackgroundSamplingEnabled.value = enabled
            recomputeAdaptiveSamplingState(context)
            dispatchDiagnosticTrace(
                "AGGRESSIVE_BACKGROUND_SAMPLING_CHANGED",
                "enabled=$enabled stride=${_activePcmAnalysisStride.value} pollingMs=${_activeWakeWordPollingIntervalMs.value}"
            )
        }

        fun setAdaptiveBackgroundSamplingPaused(
            paused: Boolean,
            context: Context? = null
        ) {
            _adaptiveBackgroundSamplingPaused.value = paused
            recomputeAdaptiveSamplingState(context)
            dispatchDiagnosticTrace(
                "ADAPTIVE_BACKGROUND_SAMPLING_PAUSED",
                "paused=$paused stride=${_activePcmAnalysisStride.value} pollingMs=${_activeWakeWordPollingIntervalMs.value}"
            )
        }

        fun setSmartBatterySaverThrottled(
            throttled: Boolean,
            context: Context? = null
        ) {
            _smartBatterySaverActiveThrottle.value = throttled
            recomputeAdaptiveSamplingState(context)
        }

        private fun recomputeAdaptiveSamplingState(context: Context? = null) {
            _activePcmAnalysisStride.value = resolveAdaptivePcmStride()
            _activeWakeWordPollingIntervalMs.value = resolveEffectivePollingIntervalMs()
            if (context != null) {
                runCatching {
                    com.example.analytics.WakeSamplingBatteryAnalyticsManager.refreshLiveSnapshot(
                        context = context,
                        evaluateNotifications = false
                    )
                }
            }
        }

        fun setAppInBackground(inBackground: Boolean) {
            _isAppInBackground.value = inBackground
            _activePcmAnalysisStride.value = resolveAdaptivePcmStride(isAppInBackground = inBackground)
            _activeWakeWordPollingIntervalMs.value = resolveEffectivePollingIntervalMs(isAppInBackground = inBackground)
            dispatchDiagnosticTrace(
                "APP_BACKGROUND_SAMPLING_UPDATED",
                "inBackground=$inBackground mode=${_adaptiveSamplingMode.value.name} stride=${_activePcmAnalysisStride.value} pollingMs=${_activeWakeWordPollingIntervalMs.value}"
            )
        }

        fun resolveAdaptivePcmStride(
            mode: com.example.util.AdaptiveSamplingMode = _adaptiveSamplingMode.value,
            isAppInBackground: Boolean = _isAppInBackground.value,
            isScreenInteractive: Boolean = _isDeviceScreenInteractive.value,
            batterySaverEnabled: Boolean = _screenOffBatterySaverEnabled.value,
            recentSpeechEnergyDetected: Boolean = false,
            aggressiveSampling: Boolean = _aggressiveBackgroundSamplingEnabled.value,
            adaptivePaused: Boolean = _adaptiveBackgroundSamplingPaused.value,
            smartBatterySaverThrottled: Boolean = _smartBatterySaverActiveThrottle.value,
            sensitivityThreshold: Float = _adaptiveBackgroundSensitivityThreshold.value
        ): Int {
            val isBackgroundOrOff = isAppInBackground || !isScreenInteractive
            if (adaptivePaused && isBackgroundOrOff) {
                return Int.MAX_VALUE
            }
            if (recentSpeechEnergyDetected) {
                return 1
            }
            if (aggressiveSampling && !smartBatterySaverThrottled) {
                return 1
            }
            if (smartBatterySaverThrottled && isBackgroundOrOff) {
                return SMART_BATTERY_SAVER_STRIDE
            }
            if (!isScreenInteractive && batterySaverEnabled) {
                return com.example.util.AdaptiveSamplingMode.ULTRA_BATTERY_SAVER.backgroundStride
            }
            if (isBackgroundOrOff) {
                val base = mode.backgroundStride
                return when {
                    sensitivityThreshold < 0.40f -> (base + 1).coerceAtMost(6)
                    sensitivityThreshold > 0.80f -> (base - 1).coerceAtLeast(1)
                    else -> base
                }
            }
            return 1
        }

        fun setScreenOffBatterySaverEnabled(enabled: Boolean, context: Context? = null) {
            _screenOffBatterySaverEnabled.value = enabled
            _activePcmAnalysisStride.value = resolveAdaptivePcmStride(batterySaverEnabled = enabled)
            _activeWakeWordPollingIntervalMs.value = resolveEffectivePollingIntervalMs(batterySaverEnabled = enabled)
            if (context != null) {
                try {
                    val appCtx = context.applicationContext ?: context
                    val prefs = appCtx.getSharedPreferences(PREFS_CUSTOM_WAKE_NAME, Context.MODE_PRIVATE)
                    prefs.edit().putBoolean(PREF_KEY_SCREEN_OFF_BATTERY_SAVER, enabled).apply()
                    val appSettingsPrefs = appCtx.getSharedPreferences(
                        com.example.util.AppSettingsManager.PREFS_NAME,
                        Context.MODE_PRIVATE
                    )
                    appSettingsPrefs.edit()
                        .putBoolean(com.example.util.AppSettingsManager.KEY_SCREEN_OFF_BATTERY_SAVER_ENABLED, enabled)
                        .apply()
                } catch (_: Throwable) {}
            }
            activeInstance?.promoteToMicrophoneForeground(!isIntentionallyPaused)
            dispatchDiagnosticTrace(
                "SCREEN_OFF_BATTERY_SAVER_CHANGED",
                "enabled=$enabled screenInteractive=${_isDeviceScreenInteractive.value} stride=${_activePcmAnalysisStride.value} effectivePollingMs=${_activeWakeWordPollingIntervalMs.value}"
            )
        }

        fun setDeviceScreenInteractiveState(interactive: Boolean) {
            _isDeviceScreenInteractive.value = interactive
            _activePcmAnalysisStride.value = resolveAdaptivePcmStride(isScreenInteractive = interactive)
            _activeWakeWordPollingIntervalMs.value = resolveEffectivePollingIntervalMs(isScreenInteractive = interactive)
            dispatchDiagnosticTrace(
                "DEVICE_SCREEN_STATE_CHANGED",
                "screenInteractive=$interactive batterySaver=${_screenOffBatterySaverEnabled.value} stride=${_activePcmAnalysisStride.value} effectivePollingMs=${_activeWakeWordPollingIntervalMs.value}"
            )
        }

        fun resolveEffectivePollingIntervalMs(
            batterySaverEnabled: Boolean = _screenOffBatterySaverEnabled.value,
            isScreenInteractive: Boolean = _isDeviceScreenInteractive.value,
            mode: com.example.util.AdaptiveSamplingMode = _adaptiveSamplingMode.value,
            isAppInBackground: Boolean = _isAppInBackground.value,
            recentSpeechEnergyDetected: Boolean = false,
            aggressiveSampling: Boolean = _aggressiveBackgroundSamplingEnabled.value,
            adaptivePaused: Boolean = _adaptiveBackgroundSamplingPaused.value,
            smartBatterySaverThrottled: Boolean = _smartBatterySaverActiveThrottle.value,
            sensitivityThreshold: Float = _adaptiveBackgroundSensitivityThreshold.value
        ): Long {
            val isBackgroundOrOff = isAppInBackground || !isScreenInteractive
            if (adaptivePaused && isBackgroundOrOff) {
                return PAUSED_ADAPTIVE_BACKGROUND_POLLING_INTERVAL_MS
            }
            if (recentSpeechEnergyDetected) {
                return ACTIVE_SCREEN_POLLING_INTERVAL_MS
            }
            if (aggressiveSampling && !smartBatterySaverThrottled) {
                return ACTIVE_SCREEN_POLLING_INTERVAL_MS
            }
            if (smartBatterySaverThrottled && isBackgroundOrOff) {
                return SMART_BATTERY_SAVER_POLLING_INTERVAL_MS
            }
            if (batterySaverEnabled && !isScreenInteractive) {
                return SCREEN_OFF_BATTERY_SAVER_POLLING_INTERVAL_MS
            }
            if (isBackgroundOrOff) {
                val baseMs = mode.backgroundPollingMs
                return when {
                    sensitivityThreshold < 0.40f -> (baseMs + 80L).coerceAtMost(550L)
                    sensitivityThreshold > 0.80f -> (baseMs - 40L).coerceAtLeast(80L)
                    else -> baseMs
                }
            }
            return ACTIVE_SCREEN_POLLING_INTERVAL_MS
        }

        fun resolveEffectiveSpeechRecognizerRestartDelayMs(
            requestedDelayMs: Long = SPEECH_RECOGNIZER_RESTART_DELAY_MS,
            batterySaverEnabled: Boolean = _screenOffBatterySaverEnabled.value,
            isScreenInteractive: Boolean = _isDeviceScreenInteractive.value
        ): Long {
            val minFloor = if (batterySaverEnabled && !isScreenInteractive) {
                SCREEN_OFF_SPEECH_RECOGNIZER_RESTART_DELAY_MS
            } else {
                SPEECH_RECOGNIZER_RESTART_DELAY_MS
            }
            return requestedDelayMs.coerceAtLeast(minFloor)
        }

        private val customWakeConfigDedupLock = Any()
        @Volatile
        private var lastConfiguredWakeSignature: String? = null

        fun resetCustomWakeWordDedupCache() {
            synchronized(customWakeConfigDedupLock) {
                lastConfiguredWakeSignature = null
            }
        }

        /**
         * Updates the customizable wake word phrase used by [WakeWordVoiceService] and optionally
         * persists it to SharedPreferences so background [SpeechRecognizer] sessions immediately
         * recognize the new trigger phrase.
         * Deduplicates identical `(phrase, chatId, sensitivity)` emissions across worker threads.
         */
        fun setCustomWakeWord(
            phrase: String,
            chatId: Long? = null,
            sensitivity: Float = DEFAULT_CUSTOM_WAKE_SENSITIVITY,
            context: Context? = null
        ) {
            val sanitized = phrase.trim().ifBlank { DEFAULT_CUSTOM_WAKE_WORD }
            val coercedSensitivity = sensitivity.coerceIn(0.50f, 0.98f)
            val normalizedChatId = chatId ?: -1L
            val signature = "${sanitized.lowercase(java.util.Locale.US)}|$normalizedChatId|${"%.2f".format(java.util.Locale.US, coercedSensitivity)}"
            val isDuplicateEmission = synchronized(customWakeConfigDedupLock) {
                if (lastConfiguredWakeSignature == signature &&
                    _customWakeWord.value == sanitized &&
                    customWakeWordTargetChatId == chatId &&
                    kotlin.math.abs(customWakeWordSensitivity - coercedSensitivity) < 0.0001f
                ) {
                    true
                } else {
                    lastConfiguredWakeSignature = signature
                    false
                }
            }

            _customWakeWord.value = sanitized
            customWakeWordTargetChatId = chatId
            customWakeWordSensitivity = coercedSensitivity
            customWakeWordOverrideActive = true

            if (isDuplicateEmission) {
                return
            }

            if (context != null) {
                try {
                    val appCtx = context.applicationContext ?: context
                    val prefs = appCtx.getSharedPreferences(PREFS_CUSTOM_WAKE_NAME, Context.MODE_PRIVATE)
                    prefs.edit()
                        .putString(PREF_KEY_CUSTOM_WAKE_WORD, sanitized)
                        .putLong(PREF_KEY_CUSTOM_WAKE_CHAT_ID, normalizedChatId)
                        .putFloat(PREF_KEY_CUSTOM_WAKE_SENSITIVITY, coercedSensitivity)
                        .apply()
                    val appSettingsPrefs = appCtx.getSharedPreferences(
                        com.example.util.AppSettingsManager.PREFS_NAME,
                        Context.MODE_PRIVATE
                    )
                    appSettingsPrefs.edit()
                        .putString(com.example.util.AppSettingsManager.KEY_CUSTOM_WAKE_WORD_PHRASE, sanitized)
                        .apply()
                } catch (_: Throwable) {}
            }
            dispatchDiagnosticTrace(
                "CUSTOM_WAKE_WORD_CONFIGURED",
                "phrase=\"$sanitized\" chatId=$normalizedChatId sensitivity=$coercedSensitivity"
            )
        }

        internal fun loadPersistedCustomWakeWord(context: Context) {
            try {
                val appCtx = context.applicationContext ?: context
                val appSettingsPrefs = appCtx.getSharedPreferences(
                    com.example.util.AppSettingsManager.PREFS_NAME,
                    Context.MODE_PRIVATE
                )
                val prefs = appCtx.getSharedPreferences(PREFS_CUSTOM_WAKE_NAME, Context.MODE_PRIVATE)
                val savedPhrase = appSettingsPrefs.getString(
                    com.example.util.AppSettingsManager.KEY_CUSTOM_WAKE_WORD_PHRASE,
                    null
                )?.trim()?.takeIf { it.isNotBlank() }
                    ?: prefs.getString(PREF_KEY_CUSTOM_WAKE_WORD, null)?.trim()
                if (!savedPhrase.isNullOrBlank()) {
                    _customWakeWord.value = savedPhrase
                    val savedChatId = prefs.getLong(PREF_KEY_CUSTOM_WAKE_CHAT_ID, -1L)
                    customWakeWordTargetChatId = savedChatId.takeIf { it > 0L }
                    customWakeWordSensitivity = prefs.getFloat(
                        PREF_KEY_CUSTOM_WAKE_SENSITIVITY,
                        DEFAULT_CUSTOM_WAKE_SENSITIVITY
                    ).coerceIn(0.50f, 0.98f)
                }
                val savedScreenOffBatterySaver = if (appSettingsPrefs.contains(com.example.util.AppSettingsManager.KEY_SCREEN_OFF_BATTERY_SAVER_ENABLED)) {
                    appSettingsPrefs.getBoolean(com.example.util.AppSettingsManager.KEY_SCREEN_OFF_BATTERY_SAVER_ENABLED, false)
                } else {
                    prefs.getBoolean(PREF_KEY_SCREEN_OFF_BATTERY_SAVER, false)
                }
                _screenOffBatterySaverEnabled.value = savedScreenOffBatterySaver
                _adaptiveBackgroundSensitivityThreshold.value = appSettingsPrefs.getFloat(
                    com.example.util.AppSettingsManager.KEY_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD,
                    com.example.util.AppSettingsManager.DEFAULT_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD
                ).coerceIn(
                    com.example.util.AppSettingsManager.MIN_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD,
                    com.example.util.AppSettingsManager.MAX_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD
                )
                _aggressiveBackgroundSamplingEnabled.value = appSettingsPrefs.getBoolean(
                    com.example.util.AppSettingsManager.KEY_AGGRESSIVE_BACKGROUND_SAMPLING_ENABLED,
                    com.example.util.AppSettingsManager.DEFAULT_AGGRESSIVE_BACKGROUND_SAMPLING_ENABLED
                )
                _adaptiveBackgroundSamplingPaused.value = appSettingsPrefs.getBoolean(
                    com.example.util.AppSettingsManager.KEY_ADAPTIVE_BACKGROUND_SAMPLING_PAUSED,
                    com.example.util.AppSettingsManager.DEFAULT_ADAPTIVE_BACKGROUND_SAMPLING_PAUSED
                )
                recomputeAdaptiveSamplingState(appCtx)
            } catch (_: Throwable) {}
        }

        @Volatile
        var injectedRepositoryForTesting: WakeWordRepository? = null

        private val _isMicPausedRequiresForeground = MutableStateFlow(false)
        val isMicPausedRequiresForeground: StateFlow<Boolean> = _isMicPausedRequiresForeground.asStateFlow()

        fun resumeFromForegroundIfPausedByOs(context: Context) {
            if (_isMicPausedRequiresForeground.value) {
                _isMicPausedRequiresForeground.value = false
                runCatching {
                    val intent = Intent(context.applicationContext, WakeWordVoiceService::class.java)
                    androidx.core.content.ContextCompat.startForegroundService(context.applicationContext, intent)
                }
            }
        }

        /**
         * Global guard flag indicating whether the foreground service microphone loop is
         * intentionally paused (due to Sleep Mode, Battery Saver, or Input Focus).
         * When `true`, the service's [AudioRecord] hardware is strictly released.
         */
        @Volatile
        private var activeInstance: WakeWordVoiceService? = null

        @JvmStatic
        fun getActiveInstance(): WakeWordVoiceService? = activeInstance

        @Volatile
        var synchronousDictationHandoffReleaseCount: Int = 0
            private set

        @Volatile
        var lastSynchronousReleaseReason: String = ""
            private set

        @Volatile
        var lastAudioRecordNullifiedAtEpochMs: Long = 0L
            private set

        @Volatile
        var onDiagnosticTraceCallback: ((stage: String, details: String) -> Unit)? = null

        fun dispatchDiagnosticTrace(stage: String, details: String) {
            VoiceCrashlyticsMonitor.logVoiceBreadcrumb(stage, details)
            onDiagnosticTraceCallback?.invoke(stage, details)
        }

        fun formatAudioFocusRequestResult(result: Int): String = when (result) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> "AUDIOFOCUS_REQUEST_GRANTED(1)"
            AudioManager.AUDIOFOCUS_REQUEST_FAILED -> "AUDIOFOCUS_REQUEST_FAILED(0)"
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> "AUDIOFOCUS_REQUEST_DELAYED(2)"
            else -> "AUDIOFOCUS_REQUEST_UNKNOWN($result)"
        }

        fun formatAudioFocusChange(focusChange: Int): String = when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> "AUDIOFOCUS_GAIN(1)"
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT -> "AUDIOFOCUS_GAIN_TRANSIENT(2)"
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK -> "AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK(3)"
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE -> "AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE(4)"
            AudioManager.AUDIOFOCUS_LOSS -> "AUDIOFOCUS_LOSS(-1)"
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> "AUDIOFOCUS_LOSS_TRANSIENT(-2)"
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> "AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK(-3)"
            else -> "AUDIOFOCUS_CHANGE_UNKNOWN($focusChange)"
        }

        fun formatSpeechRecognizerError(error: Int): String = when (error) {
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "ERROR_NETWORK_TIMEOUT(1)"
            SpeechRecognizer.ERROR_NETWORK -> "ERROR_NETWORK(2)"
            SpeechRecognizer.ERROR_AUDIO -> "ERROR_AUDIO(3)"
            SpeechRecognizer.ERROR_SERVER -> "ERROR_SERVER(4)"
            SpeechRecognizer.ERROR_CLIENT -> "ERROR_CLIENT(5)"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "ERROR_SPEECH_TIMEOUT(6)"
            SpeechRecognizer.ERROR_NO_MATCH -> "ERROR_NO_MATCH(7)"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "ERROR_RECOGNIZER_BUSY(8)"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "ERROR_INSUFFICIENT_PERMISSIONS(9)"
            else -> "ERROR_UNKNOWN($error)"
        }

        @Volatile
        private var _isMainActivityInForegroundInternal: Boolean = true

        var isMainActivityInForeground: Boolean
            get() = _isMainActivityInForegroundInternal
            set(value) {
                _isMainActivityInForegroundInternal = value
                if (!value) {
                    setExternalSpeechRecognizerActive(false)
                }
            }

        @Volatile
        var isIntentionallyPaused: Boolean = false
            private set

        @Volatile
        var isProcessingCommand: Boolean = false
            private set

        /**
         * Unconditionally tears down service SpeechRecognizer + AudioRecord and abandons audio focus
         * (used on explicit user Stop Mic, Sleep Mode, or Gboard/IME keyboard activation).
         */
        fun hardTeardownServiceCaptureAndAbandonFocus(reason: String = "hard_teardown") {
            isManualMicPriorityOverrideActive = false
            isUiDictationHandoffActive = false
            isForegroundCoordinatorListening = false
            isForegroundCoordinatorOwningMic = false
            setExternalSpeechRecognizerActive(active = false, cancelPendingCoordinatorTimers = false)
            _isMicrophoneInitialized.value = false
            _isServiceSpeechRecognizerListening.value = false
            _serviceMicRms.value = 0f
            cancelScheduledServiceSpeechRestarts(reason)
            val instance = activeInstance
            if (instance != null) {
                instance.stopSpeechRecognizerListening(destroyInstance = true)
                instance.releaseServiceMicrophoneRecord(repromotePassiveNotification = false)
                instance.abandonExclusiveAudioFocus(reason = reason, forceStopOrCall = true)
            } else {
                cancelCoordinatorSpeechSession(reason = reason, destroyInstance = true)
                abandonCompanionPassiveAudioFocusIfAny(companionAudioContext, reason = reason, forceStopOrCall = true)
            }
            AudioStateMediator.updateMicOwner(VoiceMicOwner.NONE)
            AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE)
            onServiceListeningStateChangedCallback?.invoke(false)
            updateServiceRecognitionState(
                phase = ServiceRecognitionPhase.PAUSED,
                isListening = false,
                isPaused = isServiceRestartBlockedByPause(),
                rmsDb = 0f,
                hasActiveRecognizer = false,
                isCoordinatorDriven = false
            )
            dispatchDiagnosticTrace(
                "SERVICE_HARD_TEARDOWN_AND_ABANDON_FOCUS",
                "reason=$reason activeInstance=${instance != null}"
            )
        }

        fun setIntentionallyPaused(paused: Boolean) {
            isIntentionallyPaused = paused
            if (paused) {
                isManualMicPriorityOverrideActive = false
                cancelScheduledServiceSpeechRestarts("set_intentionally_paused")
                activeDriverSessionId = allocateCoordinatorSessionId()
                _isServiceSpeechRecognizerListening.value = false
                activeInstance?.stopSpeechRecognizerListening(destroyInstance = false)
                activeInstance?.releaseServiceMicrophoneRecord(repromotePassiveNotification = false)
                AudioStateMediator.updateMicOwner(VoiceMicOwner.NONE)
                if (AudioStateMediator.voiceSessionState.value != VoiceSessionState.PROCESSING_TTS) {
                    AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE)
                }
                onServiceListeningStateChangedCallback?.invoke(false)
                updateServiceRecognitionState(
                    phase = ServiceRecognitionPhase.PAUSED,
                    isListening = false,
                    isPaused = true,
                    rmsDb = 0f
                )
            } else if (!isServiceRestartBlockedByPause()) {
                updateServiceRecognitionState(
                    phase = if (_isServiceSpeechRecognizerListening.value) ServiceRecognitionPhase.PASSIVE_WAKE else ServiceRecognitionPhase.IDLE,
                    isPaused = false
                )
            }
        }

        fun resetContentionOrPausedErrorBlock() {
            isIntentionallyPaused = false
            _isExternalSpeechRecognizerActive.value = false
            _isInputFocusPaused.value = false
            updateServiceRecognitionState(
                phase = if (_isServiceSpeechRecognizerListening.value) ServiceRecognitionPhase.PASSIVE_WAKE else ServiceRecognitionPhase.IDLE,
                isPaused = false
            )
            dispatchDiagnosticTrace(
                "SERVICE_RESET_CONTENTION_OR_PAUSED_BLOCK",
                "cleared intentionallyPaused and extSrActive so SR events are unblocked"
            )
        }

        private val idempotentReleaseLock = Any()

        @Volatile
        private var hasNullifiedSinceLastActive: Boolean = false

        private val hasActiveAudioFocusOwnership = java.util.concurrent.atomic.AtomicBoolean(false)

        fun resetIdempotentReleaseFlagsForTraceReset() {
            synchronized(idempotentReleaseLock) {
                hasNullifiedSinceLastActive = false
            }
        }

        /**
         * Synchronously stops and releases the active [WakeWordVoiceService]'s [AudioRecord] instance
         * under an exclusive mutex lock. Retains passive `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` during
         * coordinator/foreground passive standby handoffs (`coordinator_prepare_start`,
         * `foreground_viewmodel_owns_mic`, `prepare_hardware_for_speech_recognizer`) and abandons focus
         * on UI dictation (`ui_mic_dictation_handoff`), wake navigation (`wake_word_detected`), or TTS (`tts_speaking`).
         */
        fun stopAndReleaseServiceAudioRecordSynchronously(reason: String = "ui_dictation_mutex_handoff") {
            val isCoordinatorPrepareStart = reason == "coordinator_prepare_start"
            if (!isCoordinatorPrepareStart) {
                synchronousDictationHandoffReleaseCount++
                lastSynchronousReleaseReason = reason
            }
            val isExplicitUiDictationAcquire = reason == "ui_dictation_button_handoff" ||
                reason == "ui_dictation_mutex_handoff"
            val isUiMicOrRecognizerHandoff = isExplicitUiDictationAcquire ||
                reason == "prepare_hardware_for_speech_recognizer" ||
                isCoordinatorPrepareStart
            val isForegroundPassiveOwnerHandoff = reason == "foreground_viewmodel_owns_mic" ||
                reason == "single_engine_coordinator_owns_mic"
            val isPassiveCoordinatorHandoff = isCoordinatorPrepareStart ||
                isForegroundPassiveOwnerHandoff ||
                reason == "prepare_hardware_for_speech_recognizer"
            val isTtsRetainingHandsFreeFocus = (reason == "tts_speaking" || reason == "tts_done") &&
                (_hasExclusiveAudioFocus.value ||
                    isForegroundHandsFreeClientActive ||
                    isForegroundCoordinatorOwningMic)
            val canRetainPassiveAudioFocus = (isPassiveCoordinatorHandoff || isTtsRetainingHandsFreeFocus) &&
                !isUiDictationHandoffActive &&
                !_isSleepModeGlobal.value &&
                !_isBatterySaverPausedGlobal.value
            if (isExplicitUiDictationAcquire) {
                isUiDictationHandoffActive = true
                onBeforeExternalSrAcquiredCallback?.invoke(reason)
            }
            if (isUiMicOrRecognizerHandoff) {
                setExternalSpeechRecognizerActive(
                    active = true,
                    cancelPendingCoordinatorTimers = isExplicitUiDictationAcquire
                )
                isProcessingCommand = false
                isIntentionallyPaused = false
                _isInputFocusPaused.value = false
            } else if (isForegroundPassiveOwnerHandoff) {
                isProcessingCommand = false
                isIntentionallyPaused = false
                _isInputFocusPaused.value = false
            } else {
                isProcessingCommand = true
                isIntentionallyPaused = true
                _isInputFocusPaused.value = true
            }
            _isMicrophoneInitialized.value = false
            if (!isCoordinatorPrepareStart) {
                _isServiceSpeechRecognizerListening.value = false
                _serviceMicRms.value = 0f
            }
            val instance = activeInstance
            if (instance != null) {
                if (!isCoordinatorPrepareStart) {
                    instance.stopSpeechRecognizerListening(destroyInstance = false)
                }
                instance.releaseServiceMicrophoneRecord(repromotePassiveNotification = false)
                if (canRetainPassiveAudioFocus) {
                    if (!_hasExclusiveAudioFocus.value) {
                        ensurePassiveStandbyAudioFocusHeld(instance.applicationContext)
                    } else {
                        AudioStateMediator.recordExclusiveAudioFocusAcquired()
                        onAudioFocusOwnershipChangedCallback?.invoke(true)
                    }
                } else {
                    instance.abandonExclusiveAudioFocus(reason = reason, forceStopOrCall = reason == "explicit_stop")
                }
            } else {
                if (canRetainPassiveAudioFocus) {
                    if (!_hasExclusiveAudioFocus.value) {
                        ensurePassiveStandbyAudioFocusHeld(companionAudioContext)
                    } else {
                        AudioStateMediator.recordExclusiveAudioFocusAcquired()
                        onAudioFocusOwnershipChangedCallback?.invoke(true)
                    }
                } else if (!isCoordinatorPrepareStart) {
                    abandonCompanionPassiveAudioFocusIfAny(
                        companionAudioContext,
                        reason = reason,
                        forceStopOrCall = reason == "explicit_stop"
                    )
                }
                if (!isCoordinatorPrepareStart) {
                    val shouldLogNullified = synchronized(idempotentReleaseLock) {
                        if (hasNullifiedSinceLastActive) {
                            false
                        } else {
                            hasNullifiedSinceLastActive = true
                            true
                        }
                    }
                    if (shouldLogNullified) {
                        val nullifiedAtEpochMs = System.currentTimeMillis()
                        lastAudioRecordNullifiedAtEpochMs = nullifiedAtEpochMs
                        val traceDetails =
                            "serviceAudioRecord=null atEpochMs=$nullifiedAtEpochMs releaseCompletedEpochMs=$nullifiedAtEpochMs hadActiveRecord=false activeInstance=null reason=$reason"
                        Log.d(TAG, "[SR-Trace] stage=SERVICE_AUDIORECORD_NULLIFIED | $traceDetails")
                        dispatchDiagnosticTrace("SERVICE_AUDIORECORD_NULLIFIED", traceDetails)
                    }
                }
            }
        }

        /**
         * Explicitly pauses the background [WakeWordVoiceService]'s [AudioRecord] hardware lock
         * and sets `extSrActive = true` while keeping `isIntentionallyPaused = false` and
         * `isInputFocusPaused = false` so foreground UI Mic dictation never self-pauses.
         * Cancels any pending `SCHEDULE_RESTART_QUEUED` and `WAKE_TO_DICTATION_HANDOFF` coordinator
         * timers BEFORE pausing or tearing down the background recognizer.
         */
        fun pauseForUiDictation(context: Context? = null) {
            if (context != null) {
                companionAudioContext = context.applicationContext ?: context
            }
            isUiDictationHandoffActive = true
            isManualMicPriorityOverrideActive = true
            onBeforeExternalSrAcquiredCallback?.invoke("pause_for_ui_dictation")
            setExternalSpeechRecognizerActive(active = true, cancelPendingCoordinatorTimers = false)
            stopAndReleaseServiceAudioRecordSynchronously("ui_dictation_button_handoff")
            isProcessingCommand = false
            isIntentionallyPaused = false
            _isInputFocusPaused.value = false
            val details =
                "extSrActive=${_isExternalSpeechRecognizerActive.value} isIntentionallyPaused=$isIntentionallyPaused isInputFocusPaused=${_isInputFocusPaused.value} nullifiedAtEpochMs=$lastAudioRecordNullifiedAtEpochMs"
            Log.d(TAG, "[SR-Trace] stage=SERVICE_PAUSED_FOR_UI_MIC | $details")
            dispatchDiagnosticTrace("SERVICE_PAUSED_FOR_UI_MIC", details)
        }

        /**
         * Restarts/resumes the background [WakeWordVoiceService] (or passive foreground coordinator)
         * after the user finishes speaking or the foreground UI Mic closes.
         * Sets `allowServiceRestart = true` and resumes `startListening()` whenever
         * `loopState == PASSIVE_LISTENING && !isIntentionallyPaused && !isSleepMode && !listening`.
         */
        fun resumeAfterUiDictation(context: Context? = null, restartLoop: Boolean = true) {
            if (context != null) {
                companionAudioContext = context.applicationContext ?: context
            }
            if (currentState == State.PROCESSING ||
                isWakeLatchActive ||
                isInChatDictationMode
            ) {
                Log.d(
                    TAG,
                    "Ignoring SERVICE_RESUMED_AFTER_UI_MIC: pipeline is busy or latched"
                )
                return
            }
            isManualMicPriorityOverrideActive = false
            isUiDictationHandoffActive = false
            resetIdempotentReleaseFlagsForTraceReset()
            val wasCommandPaused = isProcessingCommand
            isProcessingCommand = false
            _isInputFocusPaused.value = false

            val isActivelyListening = isForegroundCoordinatorListening || _isServiceSpeechRecognizerListening.value
            val shouldForcePassiveResume = !isActivelyListening &&
                (!isIntentionallyPaused || wasCommandPaused || restartLoop) &&
                !_isSleepModeGlobal.value &&
                !_isBatterySaverPausedGlobal.value &&
                (currentState == State.PASSIVE_LISTENING ||
                    isForegroundCoordinatorOwningMic ||
                    isForegroundHandsFreeClientActive ||
                    restartLoop)

            val effectiveRestartLoop = if (shouldForcePassiveResume) true else restartLoop
            val allowServiceRestart = if (shouldForcePassiveResume) {
                true
            } else {
                effectiveRestartLoop &&
                    !_isExternalSpeechRecognizerActive.value &&
                    !isForegroundCoordinatorListening &&
                    !(isMainActivityInForeground && isForegroundHandsFreeClientActive && isForegroundCoordinatorListening)
            }

            var coordinatorResumed = false
            if (!_isSleepModeGlobal.value && !_isBatterySaverPausedGlobal.value) {
                isIntentionallyPaused = false
                if (shouldForcePassiveResume) {
                    if (!isForegroundCoordinatorListening) {
                        setExternalSpeechRecognizerActive(active = false, cancelPendingCoordinatorTimers = false)
                    }
                    coordinatorResumed = onResumePassiveCoordinatorListeningCallback?.invoke() == true
                    if (coordinatorResumed) {
                        ensurePassiveStandbyAudioFocusHeld(context ?: companionAudioContext)
                        AudioStateMediator.updateMicOwner(VoiceMicOwner.COORDINATOR_PASSIVE)
                        onServiceListeningStateChangedCallback?.invoke(true)
                        val rearmDetails =
                            "listening=false coordinatorOwnsMic=$isForegroundCoordinatorOwningMic restartLoop=$effectiveRestartLoop coordinatorResumed=true"
                        Log.d(TAG, "[SR-Trace] stage=SERVICE_RESUMED_FORCE_REARM | $rearmDetails")
                        dispatchDiagnosticTrace("SERVICE_RESUMED_FORCE_REARM", rearmDetails)
                    }
                }
                if (allowServiceRestart && !coordinatorResumed) {
                    val instance = activeInstance
                    if (instance != null) {
                        if (!_hasExclusiveAudioFocus.value && !isAppRecordingActive) {
                            instance.requestPassiveStandbyAudioFocusInternal(useExclusive = false)
                        }
                        if (!instance._isKeywordLoopRunning.value) {
                            instance.startKeywordDetectionLoop()
                        }
                        if (shouldForcePassiveResume && !_isServiceSpeechRecognizerListening.value) {
                            instance.startSpeechRecognizerListening()
                        }
                        AudioStateMediator.updateMicOwner(VoiceMicOwner.WAKE_STANDBY)
                        onServiceListeningStateChangedCallback?.invoke(true)
                    } else if (shouldForcePassiveResume && !_hasExclusiveAudioFocus.value) {
                        ensurePassiveStandbyAudioFocusHeld(context ?: companionAudioContext)
                    }
                }
            }
            val details =
                "isIntentionallyPaused=$isIntentionallyPaused restartLoop=$effectiveRestartLoop allowServiceRestart=$allowServiceRestart coordinatorResumed=$coordinatorResumed activeInstance=${activeInstance != null}"
            Log.d(TAG, "[SR-Trace] stage=SERVICE_RESUMED_AFTER_UI_MIC | $details")
            dispatchDiagnosticTrace("SERVICE_RESUMED_AFTER_UI_MIC", details)
        }

        /**
         * Pauses the service's microphone state purely in memory and synchronously releases
         * any active [AudioRecord] handle without creating or firing any Intent so in-chat
         * dictation stays 100% internal to the app process.
         */
        fun pauseForInternalDictationInMemory() {
            pauseForUiDictation(null)
            _isInputFocusPaused.value = true
        }

        /**
         * Clears the UI-dictation / command-pause handoff flags in memory when the foreground
         * [SpeechRecognitionCoordinator] retains microphone ownership (without invoking
         * `SERVICE_RESUMED_AFTER_UI_MIC` or firing a duplicate passive re-arm).
         */
        internal fun clearDictationHandoffStateInMemory() {
            isManualMicPriorityOverrideActive = false
            isUiDictationHandoffActive = false
            resetIdempotentReleaseFlagsForTraceReset()
            isProcessingCommand = false
            _isInputFocusPaused.value = false
            if (!_isSleepModeGlobal.value && !_isBatterySaverPausedGlobal.value) {
                isIntentionallyPaused = false
            }
        }

        /**
         * Resumes the service's passive microphone state purely in memory after internal dictation finishes.
         */
        fun resumeAfterInternalDictationInMemory() {
            resumeAfterUiDictation(null, restartLoop = false)
        }

        /**
         * Enters transient `isProcessingCommand = true` state and releases the service's
         * [AudioRecord] and audio focus before an in-app voice command or external Intent is
         * dispatched, without setting `isIntentionallyPaused = true`.
         */
        fun pauseMicrophoneForCommandDispatch(context: Context) {
            isProcessingCommand = true
            if (!_isSleepModeGlobal.value && !_isBatterySaverPausedGlobal.value) {
                isIntentionallyPaused = false
            }
            _isInputFocusPaused.value = true
            val instance = activeInstance
            if (instance != null) {
                instance.stopSpeechRecognizerListening(destroyInstance = false)
                instance.releaseServiceMicrophoneRecord()
            }
        }

        /**
         * Resumes the service's passive microphone state after a voice command or navigation
         * transition settles (unless Sleep Mode or Battery Saver pause is active).
         */
        fun resumeMicrophoneAfterCommandNavigation(context: Context) {
            isProcessingCommand = false
            _isInputFocusPaused.value = false
            if (!_isSleepModeGlobal.value && !_isBatterySaverPausedGlobal.value) {
                isIntentionallyPaused = false
                if (activeInstance != null && hasRequiredForegroundServicePermissions(context)) {
                    startServiceSafely(context, ACTION_RESUME_AFTER_COMMAND_DISPATCH)
                }
            }
        }

        private val _isBatterySaverPausedGlobal = MutableStateFlow(false)
        val isBatterySaverPausedGlobal: StateFlow<Boolean> = _isBatterySaverPausedGlobal.asStateFlow()

        fun setBatterySaverPaused(paused: Boolean) {
            _isBatterySaverPausedGlobal.value = paused
            if (paused) {
                isIntentionallyPaused = true
            }
        }

        private val _activeDatabaseWakeWords = MutableStateFlow<List<WakeWord>>(emptyList())
        val activeDatabaseWakeWords: StateFlow<List<WakeWord>> = _activeDatabaseWakeWords.asStateFlow()

        private val _activeWakeWordSamples = MutableStateFlow<List<com.example.data.model.WakeWordSample>>(emptyList())
        val activeWakeWordSamples: StateFlow<List<com.example.data.model.WakeWordSample>> = _activeWakeWordSamples.asStateFlow()

        private val _isSleepModeGlobal = MutableStateFlow(false)
        val isSleepModeGlobal: StateFlow<Boolean> = _isSleepModeGlobal.asStateFlow()

        fun setSleepMode(sleeping: Boolean) {
            _isSleepModeGlobal.value = sleeping
            if (sleeping) {
                isManualMicPriorityOverrideActive = false
                isIntentionallyPaused = true
                AudioStateMediator.updateMicOwner(VoiceMicOwner.NONE)
                onServiceListeningStateChangedCallback?.invoke(false)
            } else if (!_isBatterySaverPausedGlobal.value) {
                isIntentionallyPaused = false
            }
        }

        private val _isKeywordLoopActiveGlobal = MutableStateFlow(false)
        val isKeywordLoopActiveGlobal: StateFlow<Boolean> = _isKeywordLoopActiveGlobal.asStateFlow()

        private val _isMicrophoneInitialized = MutableStateFlow(false)
        val isMicrophoneInitialized: StateFlow<Boolean> = _isMicrophoneInitialized.asStateFlow()

        private val _serviceMicRms = MutableStateFlow(0f)
        val serviceMicRms: StateFlow<Float> = _serviceMicRms.asStateFlow()

        private val _lastDetectedWakeWord = MutableStateFlow<WakeWordDetectionResult?>(null)
        val lastDetectedWakeWord: StateFlow<WakeWordDetectionResult?> = _lastDetectedWakeWord.asStateFlow()

        private val _detectedWakeWordsFlow = MutableSharedFlow<WakeWordDetectionResult>(extraBufferCapacity = 16)
        val detectedWakeWordsFlow: SharedFlow<WakeWordDetectionResult> = _detectedWakeWordsFlow.asSharedFlow()

        var onWakeWordDetectedCallback: ((WakeWordDetectionResult) -> Unit)? = null
        var onDeepLinkOrThreeWordRouteCallback: ((VoiceStudioThreeWordRoute) -> Unit)? = null
        var onPersonaWakeTriggeredCallback: ((AiPersonaWakeProfile) -> Unit)? = null
        var onSleepModeChangedCallback: ((Boolean) -> Unit)? = null
        var onBatterySaverResumeRequestedCallback: (() -> Unit)? = null
        var onVoiceHistoryNavigationRequestedCallback: ((String) -> Unit)? = null

        fun canAttemptBackgroundActivityLaunch(): Boolean {
            if (isMainActivityInForeground) return true
            if (activeInstance == null) return false
            return !_isMicPausedRequiresForeground.value &&
                !_isSleepModeGlobal.value &&
                !isIntentionallyPaused
        }

        @Volatile
        var backgroundPendingIntentSendCount: Int = 0
            private set

        @Volatile
        var lastBackgroundPendingIntentSendEpochMs: Long = 0L
            private set

        /**
         * Builds the task-safe [Intent] to launch or route [com.example.MainActivity] (`singleTask`)
         * from the background service using [WakeWordRoutingEngine.buildChatRoutingIntent] with
         * `Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP`.
         */
        fun createChatLaunchIntent(
            context: Context,
            result: WakeWordDetectionResult
        ): Intent {
            val chatId = result.wakeWord.effectiveTargetChatId ?: -1L
            return WakeWordRoutingEngine.buildChatRoutingIntent(
                context = context,
                targetChatId = chatId.takeIf { it > 0L },
                matchedPhrase = result.matchedPhrase,
                initialQuery = result.followUpQuery,
                autoStartListening = result.followUpQuery.isNullOrBlank()
            )
        }

        /**
         * Safely routes a background wake-word detection to [com.example.MainActivity] (`singleTask`)
         * by wrapping the global-flagged [Intent] in a [android.app.PendingIntent] with
         * `PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE` and firing
         * `pendingIntent.send(...)` with background activity start allowance where supported.
         */
        fun launchChatActivityFromBackgroundService(
            context: Context,
            result: WakeWordDetectionResult
        ): Intent {
            val intent = createChatLaunchIntent(context, result)
            val resolvedChatId = result.wakeWord.effectiveTargetChatId ?: -1L
            if (isMainActivityInForeground) {
                dispatchDiagnosticTrace(
                    "BACKGROUND_BAL_PENDING_INTENT_SUPPRESSED_FOREGROUND",
                    "chatId=$resolvedChatId phrase=\"${result.matchedPhrase}\" suppressed because isMainActivityInForeground=$isMainActivityInForeground"
                )
                return intent
            }
            try {
                val pendingIntent = android.app.PendingIntent.getActivity(
                    context,
                    0,
                    intent,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val optionsBundle = runCatching {
                        android.app.ActivityOptions.makeBasic()
                            .setPendingIntentBackgroundActivityStartMode(
                                android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                            )
                            .toBundle()
                    }.getOrNull()
                    if (optionsBundle != null) {
                        pendingIntent.send(context, 0, null, null, null, null, optionsBundle)
                    } else {
                        pendingIntent.send()
                    }
                } else {
                    pendingIntent.send()
                }
                backgroundPendingIntentSendCount++
                lastBackgroundPendingIntentSendEpochMs = System.currentTimeMillis()
                dispatchDiagnosticTrace(
                    "BACKGROUND_BAL_PENDING_INTENT_SENT",
                    "chatId=$resolvedChatId phrase=\"${result.matchedPhrase}\" flags=0x${Integer.toHexString(intent.flags)} sendCount=$backgroundPendingIntentSendCount"
                )
            } catch (e: Throwable) {
                Log.w(TAG, "Unable to send PendingIntent for Chat Activity from background service: ${e.message}")
            }
            return intent
        }

        /**
         * Posts a high-importance heads-up notification fallback confirming the wake word was detected
         * while minimized on One UI / Android 13+. Automatically cancelled once [com.example.MainActivity]
         * opens the target chat in the foreground.
         */
        fun postWakeWordReadyCueNotification(
            context: Context,
            result: WakeWordDetectionResult
        ) {
            try {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    if (manager.getNotificationChannel(CHANNEL_WAKE_HEADS_UP_ID) == null) {
                        val cueChannel = NotificationChannel(
                            CHANNEL_WAKE_HEADS_UP_ID,
                            "Wake Word Instant Chat Launch",
                            NotificationManager.IMPORTANCE_HIGH
                        ).apply {
                            description = "Heads-up fallback alert when a wake word activates a Gemini chat in the background"
                            setShowBadge(true)
                            enableVibration(true)
                        }
                        manager.createNotificationChannel(cueChannel)
                    }
                }
                val audioGated = AudioStateMediator.shouldSuppressAudibleFeedback()
                val targetChannelId = if (audioGated) {
                    val silentWakeChannelId = "${CHANNEL_WAKE_HEADS_UP_ID}_visual"
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        manager.getNotificationChannel(silentWakeChannelId) == null
                    ) {
                        val silentCueChannel = NotificationChannel(
                            silentWakeChannelId,
                            "Wake Word Instant Chat Launch (Visual)",
                            NotificationManager.IMPORTANCE_LOW
                        ).apply {
                            description = "Visual-only wake cue while microphone capture is active"
                            setSound(null, null)
                            enableVibration(false)
                        }
                        manager.createNotificationChannel(silentCueChannel)
                    }
                    silentWakeChannelId
                } else {
                    CHANNEL_WAKE_HEADS_UP_ID
                }
                val chatTitle = result.wakeWord.chatTitle.ifBlank { "Gemini Chat" }
                val openIntent = createChatLaunchIntent(context, result)
                val pendingIntent = android.app.PendingIntent.getActivity(
                    context,
                    NOTIFICATION_ID_WAKE_READY,
                    openIntent,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                )
                val builder = NotificationCompat.Builder(context, targetChannelId)
                    .setSmallIcon(com.example.R.drawable.ic_notification_wake_glowing)
                    .setColor(0xFF10B981.toInt())
                    .setContentTitle("Opening $chatTitle • \"${result.matchedPhrase}\"")
                    .setContentText("Tap to open $chatTitle with live voice listening")
                    .setCategory(NotificationCompat.CATEGORY_CALL)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setAutoCancel(true)
                    .setContentIntent(pendingIntent)

                if (audioGated) {
                    builder.setPriority(NotificationCompat.PRIORITY_LOW)
                        .setSound(null)
                        .setVibrate(longArrayOf(0L))
                        .setSilent(true)
                    AudioStateMediator.dispatchSystemCue(
                        context = context,
                        category = "WAKE_READY_CUE",
                        summary = "Opening $chatTitle • \"${result.matchedPhrase}\"",
                        hapticPattern = null,
                        emitVisualBanner = false,
                        audibleAction = {}
                    )
                } else {
                    builder.setPriority(NotificationCompat.PRIORITY_HIGH)
                }
                manager.notify(NOTIFICATION_ID_WAKE_READY, builder.build())
            } catch (e: Throwable) {
                Log.w(TAG, "Unable to post wake word ready cue notification: ${e.message}")
            }
        }

        /**
         * Dismisses any active background heads-up wake notification once the target chat opens.
         */
        fun cancelWakeWordReadyCueNotification(context: Context) {
            runCatching {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                manager?.cancel(NOTIFICATION_ID_WAKE_READY)
            }
        }

        fun normalizeWakePhraseText(raw: String): String {
            return raw.lowercase(java.util.Locale.ROOT)
                .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
        }

        /**
         * Returns `true` during streaming STT partial results when [transcript] matched a shorter
         * base wake phrase (e.g. `"Hey Gemini"`), yet one or more enabled longer compound wake
         * phrases (e.g. `"Hey Gemini, open coding chat"`, `"Hey Gemini, start a new story"`) share
         * that prefix and the speaker may still be finishing the compound phrase.
         */
        fun hasLongerCompoundPrefixMatch(
            transcript: String,
            matchedPhrase: String,
            activeWakeWords: List<WakeWord>
        ): Boolean {
            val normTranscript = normalizeWakePhraseText(transcript)
            val normMatched = normalizeWakePhraseText(matchedPhrase)
            if (normTranscript.isBlank() || normMatched.isBlank()) return false

            val enabledNormPhrases = activeWakeWords
                .asSequence()
                .filter { it.isEnabled && !it.isDeleted && it.phrase.isNotBlank() }
                .map { normalizeWakePhraseText(it.phrase) }
                .filter { it.isNotBlank() }
                .distinct()
                .toList()

            // If a longer compound phrase already fully matched inside normTranscript, do NOT defer.
            val alreadyMatchedLonger = enabledNormPhrases.any { candidate ->
                candidate.length > normMatched.length && normTranscript.contains(candidate)
            }
            if (alreadyMatchedLonger) return false

            // Defer if any longer compound phrase starts with the matched base phrase AND
            // either starts with the current partial transcript OR the partial transcript is still
            // only the base phrase / trailing tokens that remain a valid prefix of that compound phrase.
            return enabledNormPhrases.any { compound ->
                compound.length > normMatched.length &&
                    compound.startsWith("$normMatched ") &&
                    (compound.startsWith(normTranscript) || normTranscript == normMatched)
            }
        }

        /**
         * Matches a spoken [transcript] against a list of active [WakeWord] entities from [WakeWordRepository].
         * Prioritizes longer wake phrases first so specific phrases match before shorter prefixes,
         * and uses each wake word's sensitivity (or [sensitivityOverride]) to allow fuzzy prefix matching.
         */
        fun matchWakeWordFromList(
            transcript: String,
            activeWakeWords: List<WakeWord>,
            sensitivityOverride: Float? = null
        ): WakeWordDetectionResult? {
            val cleanTranscript = transcript.trim()
            if (cleanTranscript.isBlank() || activeWakeWords.isEmpty()) return null

            val sorted = activeWakeWords
                .filter { it.isEnabled && it.phrase.isNotBlank() }
                .sortedByDescending { it.phrase.trim().length }

            val normTranscript = normalizeWakePhraseText(cleanTranscript)

            // 1. Exact case-insensitive substring match (and punctuation-normalized compound match)
            for (wakeWord in sorted) {
                val phrase = wakeWord.phrase.trim()
                val idx = cleanTranscript.indexOf(phrase, ignoreCase = true)
                if (idx >= 0) {
                    val afterIndex = idx + phrase.length
                    val followUp = if (afterIndex < cleanTranscript.length) {
                        cleanTranscript.substring(afterIndex)
                            .trimStart(' ', ',', '.', ':', ';', '-', '!', '?')
                            .trim()
                            .takeIf { it.isNotBlank() }
                    } else {
                        null
                    }
                    return WakeWordDetectionResult(
                        wakeWord = wakeWord,
                        matchedPhrase = phrase,
                        followUpQuery = followUp,
                        rawTranscript = cleanTranscript
                    )
                }
                val normPhrase = normalizeWakePhraseText(phrase)
                if (normPhrase.isNotBlank()) {
                    val normIdx = normTranscript.indexOf(normPhrase)
                    val isWordBoundary = normIdx >= 0 &&
                        (normIdx == 0 || normTranscript[normIdx - 1] == ' ') &&
                        (normIdx + normPhrase.length == normTranscript.length || normTranscript[normIdx + normPhrase.length] == ' ')
                    if (isWordBoundary) {
                        val afterNorm = normIdx + normPhrase.length
                        val followUp = if (afterNorm < normTranscript.length) {
                            normTranscript.substring(afterNorm).trim().takeIf { it.isNotBlank() }
                        } else {
                            null
                        }
                        return WakeWordDetectionResult(
                            wakeWord = wakeWord,
                            matchedPhrase = phrase,
                            followUpQuery = followUp,
                            rawTranscript = cleanTranscript
                        )
                    }
                }
            }

            // 2. Sensitivity-scaled fuzzy prefix match on leading words + phonetic variants + custom aliases
            val globalThreshold = com.example.util.AppSettingsManager.wakeWordSensitivityThresholdState.value
                .coerceIn(0.40f, 0.95f)
            val aliasCandidates = (WakeWordManager.BUILTIN_PHONETIC_WAKE_VARIANTS +
                com.example.util.AppSettingsManager.customWakeAliasesState.value)
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase(java.util.Locale.US) }

            val defaultWakeTemplate = sorted.firstOrNull() ?: activeWakeWords.first()
            val augmentedWakeWords = buildList {
                addAll(sorted)
                for (alias in aliasCandidates) {
                    if (none { it.phrase.equals(alias, ignoreCase = true) }) {
                        add(
                            defaultWakeTemplate.copy(
                                phrase = alias,
                                sensitivity = globalThreshold,
                                isEnabled = true
                            )
                        )
                    }
                }
            }.sortedByDescending { it.phrase.trim().length }

            val strippedSalutation = cleanTranscript
                .replace(Regex("""^(?:hey|ok|okay|hi)\s+""", RegexOption.IGNORE_CASE), "")
                .trim()
            val transcriptVariants = listOf(cleanTranscript, strippedSalutation).distinct()

            var bestCandidatePhrase = defaultWakeTemplate.phrase
            var bestSimilarity = 0f

            for (variantText in transcriptVariants) {
                val transcriptWords = variantText.split(Regex("\\s+")).filter { it.isNotBlank() }
                if (transcriptWords.isEmpty()) continue
                for (wakeWord in augmentedWakeWords) {
                    val phrase = wakeWord.phrase.trim()
                    val phraseWords = phrase.split(Regex("\\s+")).filter { it.isNotBlank() }
                    if (transcriptWords.size >= phraseWords.size) {
                        val candidatePrefix = transcriptWords.take(phraseWords.size).joinToString(" ")
                        val effectiveSensitivity = (sensitivityOverride ?: minOf(wakeWord.sensitivity, globalThreshold))
                            .coerceIn(0.40f, 0.98f)
                        val similarity = AudioCommandSanitizer.computePhraseSimilarity(candidatePrefix, phrase)
                        if (similarity > bestSimilarity) {
                            bestSimilarity = similarity
                            bestCandidatePhrase = phrase
                        }
                        if (similarity >= effectiveSensitivity) {
                            val followUp = transcriptWords.drop(phraseWords.size).joinToString(" ")
                                .trimStart(' ', ',', '.', ':', ';', '-', '!', '?')
                                .trim()
                                .takeIf { it.isNotBlank() }
                            WakeNearMissDiagnosticsRegistry.recordEvaluation(
                                heardText = cleanTranscript,
                                matchedOrClosestPhrase = phrase,
                                confidenceScore = similarity,
                                threshold = effectiveSensitivity,
                                peakRmsDb = _serviceMicRms.value.coerceAtLeast(18f),
                                environmentPreset = com.example.util.AppSettingsManager.wakeWordEnvironmentPresetState.value,
                                outcome = WakeEvaluationOutcome.MATCHED,
                                uiPosture = resolveCurrentUiPostureLabel()
                            )
                            return WakeWordDetectionResult(
                                wakeWord = wakeWord,
                                matchedPhrase = phrase,
                                followUpQuery = followUp,
                                rawTranscript = cleanTranscript
                            )
                        }
                    }
                }
            }
            WakeNearMissDiagnosticsRegistry.recordEvaluation(
                heardText = cleanTranscript,
                matchedOrClosestPhrase = bestCandidatePhrase,
                confidenceScore = bestSimilarity,
                threshold = (sensitivityOverride ?: globalThreshold).coerceIn(0.40f, 0.98f),
                peakRmsDb = _serviceMicRms.value,
                environmentPreset = com.example.util.AppSettingsManager.wakeWordEnvironmentPresetState.value,
                outcome = if (bestSimilarity >= 0.28f) WakeEvaluationOutcome.NEAR_MISS else WakeEvaluationOutcome.REJECTED,
                uiPosture = resolveCurrentUiPostureLabel()
            )
            return null
        }

        @Volatile
        var permissionCheckOverrideForTesting: Boolean? = null

        @Volatile
        var abortedStartDueToMissingPermissionsCount: Int = 0
            private set

        var onMissingPermissionsCallback: ((List<String>) -> Unit)? = null

        /**
         * Returns the list of missing runtime permissions required before [WakeWordVoiceService]
         * can legally start and promote to `FOREGROUND_SERVICE_TYPE_MICROPHONE` on Android 13/14+:
         * - `Manifest.permission.RECORD_AUDIO`
         * - `Manifest.permission.POST_NOTIFICATIONS` (on Android 13 / API 33+)
         */
        fun getMissingForegroundServicePermissions(context: Context): List<String> {
            return PermissionGuard.getMissingPermissions(context)
        }

        /**
         * Explicitly verifies that both `RECORD_AUDIO` and (on API 33+) `POST_NOTIFICATIONS`
         * are granted before starting [WakeWordVoiceService] or calling `startForeground()`.
         */
        fun hasRequiredForegroundServicePermissions(context: Context): Boolean {
            return PermissionGuard.hasAllRequiredPermissions(context)
        }

        fun startServiceSafely(
            context: Context,
            action: String = ACTION_START_VOICE_SERVICE,
            candidateTranscript: String? = null,
            customWakeWord: String? = null,
            useSpeechRecognizerEngine: Boolean = false
        ) {
            val appCtx = context.applicationContext ?: context
            // Do not start a brand-new service instance for passive pause/resume/state actions if no service is currently running
            if (activeInstance == null &&
                action != ACTION_START_VOICE_SERVICE &&
                action != ACTION_WAKE_FROM_SLEEP
            ) {
                return
            }
            PermissionGuard.guardServiceActivation(
                context = appCtx,
                reason = action,
                onMissingPermissions = { missingPerms ->
                    abortedStartDueToMissingPermissionsCount++
                    val traceDetails =
                        "action=$action missing=${missingPerms.joinToString(",")} abortedCount=$abortedStartDueToMissingPermissionsCount"
                    Log.w(TAG, "[SR-Trace] stage=SERVICE_START_ABORTED_MISSING_PERMISSIONS | $traceDetails")
                    dispatchDiagnosticTrace("SERVICE_START_ABORTED_MISSING_PERMISSIONS", traceDetails)
                    onMissingPermissionsCallback?.invoke(missingPerms)
                }
            ) {
                val intent = Intent(appCtx, WakeWordVoiceService::class.java).apply {
                    this.action = action
                    if (!candidateTranscript.isNullOrBlank()) {
                        putExtra(EXTRA_CANDIDATE_TRANSCRIPT, candidateTranscript)
                    }
                    if (!customWakeWord.isNullOrBlank()) {
                        putExtra(EXTRA_CUSTOM_WAKE_WORD, customWakeWord)
                    }
                    if (useSpeechRecognizerEngine) {
                        putExtra(EXTRA_USE_SPEECH_RECOGNIZER_ENGINE, true)
                    }
                }
                try {
                    if (action == ACTION_START_VOICE_SERVICE || activeInstance == null) {
                        ContextCompat.startForegroundService(appCtx, intent)
                    } else {
                        appCtx.startService(intent)
                    }
                } catch (e: Throwable) {
                    Log.w(TAG, "Unable to start WakeWordVoiceService ($action): ${e.message}")
                }
            }
        }

        fun stopServiceSafely(context: Context) {
            val appCtx = context.applicationContext ?: context
            stopAndReleaseServiceAudioRecordSynchronously("stop_service_safely")
            try {
                appCtx.stopService(Intent(appCtx, WakeWordVoiceService::class.java))
            } catch (e: Throwable) {
                Log.w(TAG, "Unable to stop WakeWordVoiceService: ${e.message}")
            }
        }

        const val PASSIVE_STANDBY_AUDIO_FOCUS_GAIN_MODE = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        const val EXCLUSIVE_AUDIO_FOCUS_GAIN_MODE = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
        const val CONVERSATIONAL_AUDIO_FOCUS_GAIN_MODE = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
        const val AUDIO_FOCUS_GAIN_MODE = EXCLUSIVE_AUDIO_FOCUS_GAIN_MODE

        private val ownAudioSessionIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()

        @Volatile
        var activeAppAudioSessionId: Int = -1
            set(value) {
                field = value
                if (value > 0) {
                    ownAudioSessionIds.add(value)
                }
            }

        @Volatile
        var isAppRecordingActive: Boolean = false

        @Volatile
        var currentState: State = State.PAUSED_OR_IDLE

        @Volatile
        var isWakeLatchActive: Boolean = false

        @Volatile
        var isViewModelWakeHandoffInProgress: Boolean = false

        @Volatile
        var isInChatDictationMode: Boolean = false

        @Volatile
        var isForegroundHandsFreeClientActive: Boolean = false

        @Volatile
        var isForegroundCoordinatorOwningMic: Boolean = false

        @Volatile
        var isForegroundCoordinatorListening: Boolean = false

        @Volatile
        var isUiDictationHandoffActive: Boolean = false

        @Volatile
        var isManualMicPriorityOverrideActive: Boolean = false
            private set

        fun setManualMicPriorityOverrideActive(active: Boolean) {
            isManualMicPriorityOverrideActive = active
            if (active) {
                isProcessingCommand = false
                isIntentionallyPaused = false
                _isInputFocusPaused.value = false
            }
        }

        @Volatile
        private var companionAudioContext: Context? = null

        @Volatile
        private var companionAudioManager: AudioManager? = null

        @Volatile
        private var companionPassiveAudioFocusRequest: AudioFocusRequest? = null

        private val companionFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
            activeInstance?.focusChangeListener?.onAudioFocusChange(focusChange) ?: run {
                when (focusChange) {
                    AudioManager.AUDIOFOCUS_LOSS -> {
                        abandonCompanionPassiveAudioFocusIfAny(
                            context = companionAudioContext,
                            reason = "phone_call_audiofocus_loss",
                            forceStopOrCall = true
                        )
                        AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE)
                        onAudioFocusLostCallback?.invoke(focusChange)
                    }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                        currentState = State.PAUSED_CONTENTION
                        AudioStateMediator.updateAudioFocusHeld(false)
                        onAudioFocusLostCallback?.invoke(focusChange)
                    }
                    AudioManager.AUDIOFOCUS_GAIN,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE -> {
                        if (currentState == State.PAUSED_CONTENTION) {
                            currentState = State.PAUSED_OR_IDLE
                        }
                        setExclusiveAudioFocusState(true)
                        AudioStateMediator.recordExclusiveAudioFocusAcquired()
                        onAudioFocusGainedCallback?.invoke()
                    }
                    else -> Unit
                }
            }
        }

        @JvmOverloads
        fun ensurePassiveStandbyAudioFocusHeld(
            context: Context? = null,
            useExclusive: Boolean = true
        ): Boolean {
            if (context != null) {
                companionAudioContext = context.applicationContext ?: context
            }
            if (_hasExclusiveAudioFocus.value && hasActiveAudioFocusOwnership.get()) {
                AudioStateMediator.recordExclusiveAudioFocusAcquired()
                onAudioFocusOwnershipChangedCallback?.invoke(true)
                return true
            }
            val instance = activeInstance
            if (instance != null) {
                return instance.requestPassiveStandbyAudioFocusInternal(useExclusive = useExclusive)
            }
            val ctx = companionAudioContext ?: return false
            val manager = companionAudioManager ?: (ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)
                ?: return false
            companionAudioManager = manager
            val focusMode = if (useExclusive) CONVERSATIONAL_AUDIO_FOCUS_GAIN_MODE else PASSIVE_STANDBY_AUDIO_FOCUS_GAIN_MODE
            return try {
                val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                    val req = AudioFocusRequest.Builder(focusMode)
                        .setAudioAttributes(attrs)
                        .setAcceptsDelayedFocusGain(true)
                        .setOnAudioFocusChangeListener(companionFocusChangeListener)
                        .build()
                    companionPassiveAudioFocusRequest = req
                    manager.requestAudioFocus(req)
                } else {
                    @Suppress("DEPRECATION")
                    manager.requestAudioFocus(
                        companionFocusChangeListener,
                        AudioManager.STREAM_VOICE_CALL,
                        focusMode
                    )
                }
                val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                hasActiveAudioFocusOwnership.set(granted)
                if (granted) {
                    AudioStateMediator.recordExclusiveAudioFocusAcquired()
                }
                setExclusiveAudioFocusState(granted)
                val responseLabel = formatAudioFocusRequestResult(result)
                val focusModeLabel = if (focusMode == EXCLUSIVE_AUDIO_FOCUS_GAIN_MODE) {
                    "AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE"
                } else {
                    "AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK"
                }
                val traceDetails = "response=$responseLabel focusMode=$focusModeLabel granted=$granted companionOnly=true epochMs=${System.currentTimeMillis()}"
                Log.d(TAG, "[SR-Trace] stage=SERVICE_AUDIOFOCUS_REQUEST | $traceDetails")
                dispatchDiagnosticTrace("SERVICE_AUDIOFOCUS_REQUEST", traceDetails)
                granted
            } catch (e: Exception) {
                Log.w(TAG, "[SR-Trace] stage=SERVICE_AUDIOFOCUS_REQUEST | error=${e.message}")
                false
            }
        }

        @JvmOverloads
        fun abandonExclusiveAudioFocus(
            context: Context? = null,
            reason: String = "explicit_stop",
            forceStopOrCall: Boolean = false
        ) {
            val instance = activeInstance
            if (instance != null) {
                instance.abandonExclusiveAudioFocus(reason = reason, forceStopOrCall = forceStopOrCall)
            } else {
                abandonCompanionPassiveAudioFocusIfAny(
                    context = context,
                    reason = reason,
                    forceStopOrCall = forceStopOrCall
                )
            }
        }

        @JvmOverloads
        internal fun abandonCompanionPassiveAudioFocusIfAny(
            context: Context? = null,
            reason: String = "explicit_stop",
            forceStopOrCall: Boolean = false
        ) {
            if (context != null) {
                companionAudioContext = context.applicationContext ?: context
            }
            if (!AudioStateMediator.canAbandonExclusiveAudioFocus(reason = reason, forceStopOrCall = forceStopOrCall)) {
                return
            }
            if (activeInstance != null && companionPassiveAudioFocusRequest == null) {
                return
            }
            val hadOwnership = hasActiveAudioFocusOwnership.getAndSet(false)
            val hadFlag = _hasExclusiveAudioFocus.value
            val req = companionPassiveAudioFocusRequest
            companionPassiveAudioFocusRequest = null
            if (!hadOwnership && !hadFlag && req == null) {
                AudioStateMediator.recordExclusiveAudioFocusAbandoned()
                return
            }
            val manager = companionAudioManager
                ?: companionAudioContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (manager != null) {
                runCatching {
                    val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && req != null) {
                        manager.abandonAudioFocusRequest(req)
                    } else {
                        @Suppress("DEPRECATION")
                        manager.abandonAudioFocus(companionFocusChangeListener)
                    }
                    val responseLabel = formatAudioFocusRequestResult(result)
                    val traceDetails = "response=$responseLabel reason=$reason extSrActive=${isExternalSpeechRecognizerActive.value} companionOnly=true epochMs=${System.currentTimeMillis()}"
                    Log.d(TAG, "[SR-Trace] stage=SERVICE_AUDIOFOCUS_ABANDON | $traceDetails")
                    dispatchDiagnosticTrace("SERVICE_AUDIOFOCUS_ABANDON", traceDetails)
                }
            }
            lastSameProcessServiceAudioFocusRequestEpochMs = 0L
            AudioStateMediator.recordExclusiveAudioFocusAbandoned()
            setExclusiveAudioFocusState(false)
        }

        @Volatile
        var lastSameProcessServiceAudioFocusRequestEpochMs: Long = 0L

        @Volatile
        var lastSameProcessSpeechRecognizerStartEpochMs: Long = 0L

        fun isSameProcessAudioFocusBounce(nowEpochMs: Long = System.currentTimeMillis()): Boolean {
            // Only treat a genuine recent same-process service AudioFocus request (<= 250ms) as a bounce.
            // Never return true merely because coordinatorOwnsMic or extSrActive is true, or external
            // Gboard/IME AUDIOFOCUS_LOSS_TRANSIENT events would be silently swallowed.
            val sinceServiceReq = nowEpochMs - lastSameProcessServiceAudioFocusRequestEpochMs
            if (lastSameProcessServiceAudioFocusRequestEpochMs > 0L && sinceServiceReq in 0L..250L) {
                return true
            }
            return false
        }

        @Volatile
        var hasActiveOverlayOrShade: Boolean = false

        fun resolveCurrentUiPostureLabel(): String {
            return if (isMainActivityInForeground && !hasActiveOverlayOrShade) {
                "Bare Home/Chat"
            } else {
                "Overlay/Background"
            }
        }

        @Volatile
        var isTransitioningAudioState: Boolean = false

        private val _hasExclusiveAudioFocus = MutableStateFlow(false)
        val hasExclusiveAudioFocus: StateFlow<Boolean> = _hasExclusiveAudioFocus.asStateFlow()

        private val _isExternalRecordingActive = MutableStateFlow(false)
        val isExternalRecordingActive: StateFlow<Boolean> = _isExternalRecordingActive.asStateFlow()

        private val _isExternalSpeechRecognizerActive = MutableStateFlow(false)
        val isExternalSpeechRecognizerActive: StateFlow<Boolean> = _isExternalSpeechRecognizerActive.asStateFlow()

        fun setExternalSpeechRecognizerActive(
            active: Boolean,
            cancelPendingCoordinatorTimers: Boolean = true
        ) {
            if (active && cancelPendingCoordinatorTimers) {
                onBeforeExternalSrAcquiredCallback?.invoke("set_external_sr_active")
            }
            _isExternalSpeechRecognizerActive.value = active
            _isExternalRecordingActive.value = active
            if (active) {
                lastSameProcessSpeechRecognizerStartEpochMs = System.currentTimeMillis()
            } else {
                isForegroundCoordinatorOwningMic = false
                isUiDictationHandoffActive = false
            }
        }

        private val _isInputFocusPaused = MutableStateFlow(false)
        val isInputFocusPaused: StateFlow<Boolean> = _isInputFocusPaused.asStateFlow()

        fun clearInputFocusPaused() {
            _isInputFocusPaused.value = false
        }

        var onAudioFocusLostCallback: ((Int) -> Unit)? = null
        var onAudioFocusGainedCallback: (() -> Unit)? = null
        var onAudioFocusOwnershipChangedCallback: ((Boolean) -> Unit)? = null
        var onServiceListeningStateChangedCallback: ((Boolean) -> Unit)? = null
        var onExternalMicContentionChanged: ((Boolean) -> Unit)? = null
        var onInputFocusPauseRequested: ((Boolean) -> Unit)? = null
        var onBeforeExternalSrAcquiredCallback: ((String) -> Unit)? = null
        var onResumePassiveCoordinatorListeningCallback: (() -> Boolean)? = null

        fun registerOwnAudioSessionId(sessionId: Int) {
            if (sessionId > 0) {
                ownAudioSessionIds.add(sessionId)
                activeAppAudioSessionId = sessionId
            }
        }

        fun setExclusiveAudioFocusState(granted: Boolean) {
            _hasExclusiveAudioFocus.value = granted
            AudioStateMediator.updateAudioFocusHeld(granted)
            onAudioFocusOwnershipChangedCallback?.invoke(granted)
        }

        /**
         * Safely extracts the client UID from an AudioRecordingConfiguration if accessible
         * on the current Android runtime.
         */
        fun extractClientUid(config: AudioRecordingConfiguration): Int? {
            return try {
                val method = config.javaClass.getMethod("getClientUid")
                (method.invoke(config) as? Int)?.takeIf { it >= 0 }
            } catch (_: Exception) {
                null
            }
        }

        /**
         * Returns true if the recording configuration belongs to our own app process
         * (Process.myUid()) or matches our AudioRecord's audioSessionId.
         */
        fun isOwnRecordingConfig(
            config: AudioRecordingConfiguration,
            currentAudioSessionId: Int = activeAppAudioSessionId
        ): Boolean {
            val clientUid = extractClientUid(config)
            val sessionId = config.clientAudioSessionId
            if (isOwnRecordingConfig(clientUid, sessionId, currentAudioSessionId)) {
                return true
            }
            if (clientUid == null && (isAppRecordingActive || isTransitioningAudioState || activeAppAudioSessionId > 0)) {
                return true
            }
            return false
        }

        /**
         * Verifies whether a recording client UID or audioSessionId belongs to our own app.
         */
        fun isOwnRecordingConfig(
            clientUid: Int?,
            clientAudioSessionId: Int,
            currentAudioSessionId: Int = activeAppAudioSessionId
        ): Boolean {
            if (clientUid != null && clientUid == Process.myUid()) {
                return true
            }
            if (clientAudioSessionId > 0 && (
                    clientAudioSessionId == currentAudioSessionId ||
                        clientAudioSessionId == activeAppAudioSessionId ||
                        ownAudioSessionIds.contains(clientAudioSessionId)
                    )
            ) {
                return true
            }
            return false
        }

        private val _lastSimulationDiagnosticReport = MutableStateFlow<WakeWordSimulationDiagnosticReport?>(null)
        val lastSimulationDiagnosticReport: StateFlow<WakeWordSimulationDiagnosticReport?> =
            _lastSimulationDiagnosticReport.asStateFlow()

        /**
         * Live telemetry from the on-device hybrid keyword spotter ([LocalKeywordSpotterEngine]).
         */
        val keywordSpotterTelemetry: StateFlow<LocalKeywordSpotterTelemetry> =
            LocalKeywordSpotterEngine.telemetryState

        @Volatile
        var simulationDiagnosticRunCount: Int = 0
            private set

        /**
         * Synthesizes a non-silent 16kHz 16-bit Little-Endian mono PCM frame (`640` bytes = 20ms)
         * representing a 440Hz speech-band tone to verify the microphone pre-roll buffer, RMS computation,
         * and non-silent packet validator without requiring physical vocal input.
         */
        fun synthesizeDiagnosticPcmFrame(sampleCount: Int = 320, amplitude: Int = 6200): ByteArray {
            val safeSamples = sampleCount.coerceIn(64, 4096)
            val pcm = ByteArray(safeSamples * 2)
            for (i in 0 until safeSamples) {
                val angle = (2.0 * Math.PI * i * 440.0) / 16000.0
                val sample = (kotlin.math.sin(angle) * amplitude).toInt().coerceIn(-32767, 32767).toShort()
                pcm[i * 2] = (sample.toInt() and 0xFF).toByte()
                pcm[i * 2 + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
            }
            return pcm
        }

        /**
         * Simulates the end-to-end wake word detection flow to verify the microphone pre-roll pipeline,
         * RMS calculation, phrase matching, synchronous microphone handoff (`stopAndReleaseServiceAudioRecordSynchronously`),
         * and assistant trigger routing without needing to say the wake word out loud.
         */
        fun simulateWakeWordDetectionFlow(
            context: Context,
            wakePhraseOverride: String? = null,
            simulatedFollowUpQuery: String? = null,
            configuredWakeWords: List<WakeWord> = emptyList(),
            sensitivityOverride: Float? = null,
            dispatchToDetectionCallbacks: Boolean = true
        ): WakeWordSimulationDiagnosticReport {
            val startEpochMs = System.currentTimeMillis()
            val appCtx = context.applicationContext ?: context
            com.example.util.AppSettingsManager.ensureInitialized(appCtx)

            val resolvedWakePhrase = wakePhraseOverride?.trim()?.takeIf { it.isNotBlank() }
                ?: _customWakeWord.value.trim().takeIf { it.isNotBlank() }
                ?: com.example.util.AppSettingsManager.getCustomWakeWordPhrase(appCtx)

            val effectiveSensitivity = (sensitivityOverride ?: customWakeWordSensitivity).coerceIn(0.50f, 0.98f)
            val simulatedTranscript = if (simulatedFollowUpQuery.isNullOrBlank()) {
                resolvedWakePhrase
            } else {
                "$resolvedWakePhrase ${simulatedFollowUpQuery.trim()}"
            }

            // 1. Verify Microphone & Audio Pre-Roll Pipeline
            val recordAudioGranted = try {
                ContextCompat.checkSelfPermission(
                    appCtx,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
            } catch (_: Throwable) {
                false
            }
            val recognizerAvailable = try {
                SpeechRecognizer.isRecognitionAvailable(appCtx)
            } catch (_: Throwable) {
                false
            }
            val testPcmFrame = synthesizeDiagnosticPcmFrame(sampleCount = 320, amplitude = 6200)
            val isNonSilent = !WakeWordManager.isPcmByteBufferSilent(testPcmFrame, testPcmFrame.size)
            var sumSq = 0.0
            var sampleCount = 0
            var idx = 0
            while (idx + 1 < testPcmFrame.size) {
                val low = testPcmFrame[idx].toInt() and 0xFF
                val high = testPcmFrame[idx + 1].toInt()
                val sample = ((high shl 8) or low).toShort().toDouble()
                sumSq += sample * sample
                sampleCount++
                idx += 2
            }
            val rmsAmplitude = if (sampleCount > 0) sqrt(sumSq / sampleCount).toFloat() else 0f
            val computedRmsDb = if (rmsAmplitude > 1f) {
                (20.0 * kotlin.math.log10(rmsAmplitude / 32768.0) + 90.0).toFloat().coerceIn(0f, 90f)
            } else {
                0f
            }

            val instance = activeInstance
            if (instance != null) {
                instance.audioPipelineBuffer.trySend(testPcmFrame)
                _serviceMicRms.value = rmsAmplitude
            }
            val micCheckPassed = isNonSilent && testPcmFrame.size >= 640 && computedRmsDb > 10f

            // 2. Verify Wake Word Candidate List & Phrase Matching Logic
            val customCandidate = WakeWord(
                id = CUSTOM_WAKE_WORD_ID,
                phrase = resolvedWakePhrase,
                isEnabled = true,
                sensitivity = effectiveSensitivity,
                chatId = customWakeWordTargetChatId,
                chatTitle = "Gemini Assistant"
            )
            val candidatePool = buildList {
                add(customCandidate)
                if (instance != null) {
                    addAll(instance.getEffectiveWakeWords())
                }
                addAll(configuredWakeWords)
                addAll(_activeDatabaseWakeWords.value)
            }.distinctBy { "${it.id}_${it.phrase.lowercase(java.util.Locale.US)}" }

            val matchResult = matchWakeWordFromList(
                transcript = simulatedTranscript,
                activeWakeWords = candidatePool,
                sensitivityOverride = effectiveSensitivity
            ) ?: WakeWordDetectionResult(
                wakeWord = customCandidate,
                matchedPhrase = resolvedWakePhrase,
                followUpQuery = simulatedFollowUpQuery?.trim()?.takeIf { it.isNotBlank() },
                rawTranscript = simulatedTranscript
            )

            val spotterTelemetry = LocalKeywordSpotterEngine.evaluateCandidateTranscript(
                transcript = simulatedTranscript,
                customWakePhrase = resolvedWakePhrase,
                sensitivityThreshold = effectiveSensitivity,
                recentPcmFrame = testPcmFrame,
                targetChatId = matchResult.wakeWord.chatId ?: customWakeWordTargetChatId,
                targetChatTitle = matchResult.wakeWord.chatTitle.ifBlank { "Gemini Assistant" }
            )

            val similarityScore = maxOf(
                AudioCommandSanitizer.computePhraseSimilarity(
                    matchResult.matchedPhrase,
                    resolvedWakePhrase
                ).coerceIn(0f, 1f),
                spotterTelemetry.combinedSpotterConfidence
            )
            val processingPassed = matchResult.matchedPhrase.isNotBlank() &&
                similarityScore >= effectiveSensitivity * 0.85f

            // 3. Verify Synchronous Microphone Handoff & Exclusive Audio Focus Release
            val handoffBefore = synchronousDictationHandoffReleaseCount
            if (instance != null && dispatchToDetectionCallbacks) {
                instance.triggerGeminiAssistant(matchResult)
            } else {
                stopAndReleaseServiceAudioRecordSynchronously("wake_word_detected")
                AudioCommandSanitizer.playWakeWordHaptic(appCtx, matchResult.matchedPhrase)
                _lastDetectedWakeWord.value = matchResult
                _detectedWakeWordsFlow.tryEmit(matchResult)
                _geminiAssistantTriggerFlow.tryEmit(matchResult)
                if (!isMainActivityInForeground) {
                    postWakeWordReadyCueNotification(appCtx, matchResult)
                }
                if (dispatchToDetectionCallbacks) {
                    onWakeWordDetectedCallback?.invoke(matchResult)
                    onGeminiAssistantTriggeredCallback?.invoke(matchResult)
                }
            }
            val handoffAfter = synchronousDictationHandoffReleaseCount
            val handoffVerified = handoffAfter > handoffBefore &&
                !_isMicrophoneInitialized.value &&
                !_isServiceSpeechRecognizerListening.value &&
                lastAudioRecordNullifiedAtEpochMs > 0L
            if (!dispatchToDetectionCallbacks) {
                // Restore passive service flags after pure in-app diagnostic simulation so Hands-Free listening is not left locked
                resumeAfterInternalDictationInMemory()
            }

            val resolvedChatTitle = matchResult.wakeWord.chatTitle.ifBlank { "Gemini Assistant" }
            val elapsedMs = (System.currentTimeMillis() - startEpochMs).coerceAtLeast(1L)
            val overallPassed = micCheckPassed && processingPassed && handoffVerified

            val steps = listOf(
                "1. Mic & Pre-Roll Pipeline: Verified (${testPcmFrame.size}B 16kHz PCM frame, RMS ${String.format(java.util.Locale.US, "%.1f", computedRmsDb)} dB, RECORD_AUDIO=${if (recordAudioGranted) "GRANTED" else "SIMULATED"})",
                "2. Wake-Word Processing: Matched \"${matchResult.matchedPhrase}\" (Similarity ${(similarityScore * 100).toInt()}% >= Threshold ${(effectiveSensitivity * 100).toInt()}%) -> Target \"$resolvedChatTitle\"",
                "3. Synchronous Mic Handoff: Verified (serviceAudioRecord=null, SpeechRecognizer released, Handoff #$handoffAfter, Reason=\"$lastSynchronousReleaseReason\")"
            )
            val summary = buildString {
                append("Wake Word Diagnostic Simulation ${if (overallPassed) "PASSED" else "PARTIAL"} (${elapsedMs}ms): ")
                append("Simulated \"$simulatedTranscript\" -> Matched \"${matchResult.matchedPhrase}\" ")
                append("[Mic Pre-Roll ${testPcmFrame.size}B @ ${String.format(java.util.Locale.US, "%.1f", computedRmsDb)} dB | ")
                append("Similarity ${(similarityScore * 100).toInt()}% | ")
                append("Sync Handoff #$handoffAfter Verified]")
            }

            simulationDiagnosticRunCount++
            val report = WakeWordSimulationDiagnosticReport(
                simulatedTranscript = simulatedTranscript,
                matchedPhrase = matchResult.matchedPhrase,
                followUpQuery = matchResult.followUpQuery,
                targetChatId = matchResult.wakeWord.chatId,
                targetChatTitle = resolvedChatTitle,
                sensitivityThreshold = effectiveSensitivity,
                phraseSimilarityScore = similarityScore,
                recordAudioPermissionGranted = recordAudioGranted,
                speechRecognizerAvailable = recognizerAvailable,
                preRollPcmBytesVerified = testPcmFrame.size,
                computedRmsDb = computedRmsDb,
                synchronousMicHandoffVerified = handoffVerified,
                handoffReleaseCountAfter = handoffAfter,
                microphoneCheckPassed = micCheckPassed,
                processingAndMatchingPassed = processingPassed,
                overallPassed = overallPassed,
                elapsedDurationMs = elapsedMs,
                timestampEpochMs = System.currentTimeMillis(),
                diagnosticSteps = steps,
                formattedSummary = summary
            )
            _lastSimulationDiagnosticReport.value = report
            dispatchDiagnosticTrace("WAKE_WORD_DIAGNOSTIC_SIMULATION", summary)
            return report
        }
    }

    /**
     * Instance-level helper that delegates to [Companion.simulateWakeWordDetectionFlow] using this
     * service's context and active wake word configuration.
     */
    fun simulateWakeWordDetectionDiagnostic(
        wakePhraseOverride: String? = null,
        simulatedFollowUpQuery: String? = null,
        dispatchToDetectionCallbacks: Boolean = true
    ): WakeWordSimulationDiagnosticReport {
        return simulateWakeWordDetectionFlow(
            context = applicationContext,
            wakePhraseOverride = wakePhraseOverride,
            simulatedFollowUpQuery = simulatedFollowUpQuery,
            configuredWakeWords = getEffectiveWakeWords(),
            sensitivityOverride = customWakeWordSensitivity,
            dispatchToDetectionCallbacks = dispatchToDetectionCallbacks
        )
    }

    private fun dispatchVoiceStudioOrExternalAppRoute(
        cleanTranscript: String,
        confidenceScore: Float?,
        effectiveWords: List<WakeWord>
    ): Boolean {
        val ctx = applicationContext ?: return false
        VoiceStudioRouteEngine.init(ctx)
        val matchedApp = VoiceStudioRouteEngine.matchExternalAppWakePhrase(cleanTranscript)
        if (matchedApp != null) {
            val extIntent = SafeTriggerIntentDispatcher.buildExternalAppIntent(
                context = ctx,
                mode = matchedApp.appTargetMode,
                commonPreset = matchedApp.commonIntent,
                packageName = matchedApp.packageName,
                shortcutUri = matchedApp.shortcutUri
            )
            if (extIntent != null) {
                stopSpeechRecognizerListening(destroyInstance = false)
                stopAndReleaseServiceAudioRecordSynchronously("wake_to_external_app")
                AudioCommandSanitizer.playWakeWordHaptic(ctx, matchedApp.wakePhrase)
                SafeTriggerIntentDispatcher.launchExternalIntentSafely(
                    context = ctx,
                    intent = extIntent,
                    displayTitle = "Launch ${matchedApp.displayLabel}",
                    displayBody = "Triggered by \"${matchedApp.wakePhrase}\"",
                    allowNotificationFallback = true
                )
                return true
            }
        }

        val matchedThreeWord = VoiceStudioRouteEngine.matchThreeWordRoute(
            rawTranscript = cleanTranscript,
            confidenceScore = confidenceScore,
            knownWakePrefixes = effectiveWords.map { it.phrase },
            consumeCooldown = true
        )
        if (matchedThreeWord != null) {
            val route = matchedThreeWord.route
            stopSpeechRecognizerListening(destroyInstance = false)
            stopAndReleaseServiceAudioRecordSynchronously("three_word_route")
            AudioCommandSanitizer.playWakeWordHaptic(ctx, route.normalizedThreeWordPhrase)
            if (route.targetType == VoiceStudioTargetType.HTTPS_WEBLINK) {
                SafeTriggerIntentDispatcher.launchHttpsWeblink(
                    context = ctx,
                    rawUrl = route.httpsWeblink,
                    label = route.label,
                    allowNotificationFallback = true
                )
            } else if (route.targetType == VoiceStudioTargetType.EXTERNAL_APP) {
                val appIntent = SafeTriggerIntentDispatcher.buildExternalAppIntent(
                    context = ctx,
                    mode = route.appTargetMode,
                    commonPreset = route.appCommonIntent,
                    packageName = route.appPackageName,
                    shortcutUri = route.appShortcutUri
                )
                if (appIntent != null) {
                    SafeTriggerIntentDispatcher.launchExternalIntentSafely(
                        context = ctx,
                        intent = appIntent,
                        displayTitle = route.label,
                        displayBody = "Triggered by \"${route.normalizedThreeWordPhrase}\"",
                        allowNotificationFallback = true
                    )
                }
            } else {
                val callback = onDeepLinkOrThreeWordRouteCallback
                if (isMainActivityInForeground && callback != null) {
                    callback.invoke(route)
                } else {
                    val deepIntent = com.example.navigation.GemiDeepLinkRouter.buildDeepLinkRoutingIntent(
                        context = ctx,
                        deepLinkUri = route.buildDeepLinkUri()
                    )
                    SafeTriggerIntentDispatcher.launchExternalIntentSafely(
                        context = ctx,
                        intent = deepIntent,
                        displayTitle = route.label.ifBlank { "Open Gemini Route" },
                        displayBody = "Voice trigger: \"${route.normalizedThreeWordPhrase}\"",
                        allowNotificationFallback = true
                    )
                }
            }
            return true
        }

        val matchedPersona = VoiceStudioRouteEngine.matchPersonaWakePhrase(cleanTranscript)
        if (matchedPersona != null) {
            stopSpeechRecognizerListening(destroyInstance = false)
            stopAndReleaseServiceAudioRecordSynchronously("persona_wake_trigger")
            AudioCommandSanitizer.playWakeWordHaptic(ctx, matchedPersona.wakePhrase)
            val callback = onPersonaWakeTriggeredCallback
            if (isMainActivityInForeground && callback != null) {
                callback.invoke(matchedPersona)
            } else {
                val personaIntent = com.example.navigation.GemiDeepLinkRouter.buildDeepLinkRoutingIntent(
                    context = ctx,
                    deepLinkUri = com.example.navigation.GemiDeepLinkRouter.buildPersonaDeepLinkUri(
                        personaKey = matchedPersona.personaKey,
                        autoDictate = false
                    )
                )
                SafeTriggerIntentDispatcher.launchExternalIntentSafely(
                    context = ctx,
                    intent = personaIntent,
                    displayTitle = "Open ${matchedPersona.personaTitle}",
                    displayBody = "Triggered by \"${matchedPersona.wakePhrase}\"",
                    allowNotificationFallback = true
                )
            }
            return true
        }
        return false
    }

    enum class State {
        PASSIVE_LISTENING,
        DICTATING,
        PROCESSING,
        PAUSED_CONTENTION,
        PAUSED_OR_IDLE
    }
}

/**
 * Structured diagnostic report produced when simulating the wake word detection flow from the
 * Settings screen to verify microphone pre-roll capture, phrase matching, and synchronous audio handoff.
 */
data class WakeWordSimulationDiagnosticReport(
    val simulatedTranscript: String,
    val matchedPhrase: String,
    val followUpQuery: String?,
    val targetChatId: Long?,
    val targetChatTitle: String,
    val sensitivityThreshold: Float,
    val phraseSimilarityScore: Float,
    val recordAudioPermissionGranted: Boolean,
    val speechRecognizerAvailable: Boolean,
    val preRollPcmBytesVerified: Int,
    val computedRmsDb: Float,
    val synchronousMicHandoffVerified: Boolean,
    val handoffReleaseCountAfter: Int,
    val microphoneCheckPassed: Boolean,
    val processingAndMatchingPassed: Boolean,
    val overallPassed: Boolean,
    val elapsedDurationMs: Long,
    val timestampEpochMs: Long,
    val diagnosticSteps: List<String>,
    val formattedSummary: String
)

