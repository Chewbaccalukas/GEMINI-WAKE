package com.example.voice

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import com.example.util.VoiceCrashlyticsMonitor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Additive voice dictation routing target so Nexus Workspace File Editor and Vault Notes
 * share the single [SpeechRecognitionCoordinator] instance without secondary AudioRecord/SpeechRecognizer contention.
 */
enum class AudioRouteTarget {
    MAIN_CHAT,
    NEXUS_VAULT_NOTE,
    NEXUS_FILE_EDITOR
}

/**
 * Coordinates Android [SpeechRecognizer] lifecycle and [RecognitionListener] callbacks
 * to prevent repetitive system chime ("ding") restart loops:
 *
 * 1. **No Immediate Restart on `onEndOfSpeech()` or `ERROR_NO_MATCH` (7) / `ERROR_SPEECH_TIMEOUT` (6)**:
 *    - `onEndOfSpeech()` only updates internal state and waits for `onResults()` or `onError()`.
 *    - `ERROR_NO_MATCH` and `ERROR_SPEECH_TIMEOUT` increment [consecutiveIdleTimeouts] and stop
 *      auto-restarting once [maxIdleTimeoutRestarts] is reached.
 * 2. **Debounced Auto-Restart ($\ge 1500\text{ms}$)**:
 *    - Any automatic restart is debounced by at least [MIN_RESTART_DEBOUNCE_MS] (`1500ms`, default
 *      [DEFAULT_RESTART_DEBOUNCE_MS] = `1800ms`) and rate-limited against [lastStartAttemptEpochMs].
 * 3. **Strict Pause / Sleep / Processing Guards**:
 *    - Checks [isIntentionallyPaused], [isAsleep], [isProcessing], and [isExternalGuardBlocked]
 *      both when scheduling and immediately before invoking [SpeechRecognizer.startListening].
 * 4. **Temporary `AudioManager.STREAM_SYSTEM` Mute Around `startListening()`**:
 *    - Temporarily mutes `AudioManager.STREAM_SYSTEM` right before `startListening()` to suppress
 *      the OS start chime and restores the original stream state in `onReadyForSpeech()` (with
 *      safety fallbacks in `onError()`, `stopListening()`, `destroy()`, and a watchdog timer).
 */
class SpeechRecognitionCoordinator(
    context: Context,
    private val scope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val maxIdleTimeoutRestarts: Int = DEFAULT_MAX_IDLE_TIMEOUT_RESTARTS,
    private val maxTransientErrorRestarts: Int = DEFAULT_MAX_TRANSIENT_ERROR_RESTARTS,
    private val muteSystemChimeOnStart: Boolean = true,
    private val hasRecordAudioPermission: () -> Boolean = { true },
    private val hasActiveWindowFocus: () -> Boolean = { true },
    private val isContinuousModeEnabled: () -> Boolean = { false },
    private val isPassiveWakeListeningEnabled: () -> Boolean = { false },
    private val shouldKeepContinuousChatDictation: () -> Boolean = { false },
    private val autoStartOnWindowFocus: Boolean = true,
    private val isExternalGuardBlocked: () -> Boolean = { false },
    private val onPrepareHardwareBeforeStart: () -> Unit = {},
    private val onReadyStateChanged: (Boolean, String) -> Unit = { _, _ -> },
    private val onStatusMessage: (String) -> Unit = {},
    private val onRmsChangedCallback: (Float) -> Unit = {},
    private val onAudioBufferReceived: (ByteArray) -> Unit = {},
    private val onPartialTranscripts: (List<String>) -> Unit = {},
    private val onFinalTranscripts: (List<String>) -> Boolean = { false },
    private val activeWakeWordsProvider: () -> Collection<String> = { emptyList() },
    private val onOneBreathWakeQueryFinalized: (matchedWakePhrase: String, trailingPrompt: String) -> Boolean = { _, _ -> false },
    private val onBargeInSpeechDetected: () -> Unit = {},
    private val onInsufficientPermissions: () -> Unit = {},
    private val onSilenceTimeoutDuringVoiceTurn: () -> Unit = {},
    private val onIdleThresholdReached: () -> Unit = {},
    private val onFallbackToPcmRequested: () -> Unit = {},
    private val onDictationModeExited: () -> Unit = {},
    private val onDictationErrorClientPartialStaged: (String) -> Unit = {},
    private val dictationSilenceThresholdMsProvider: () -> Long = { 0L },
    private val onDictationSilencePromptChanged: (Boolean, Long) -> Unit = { _, _ -> },
    private val preferBuiltInMicProvider: () -> Boolean = { com.example.util.AppSettingsManager.preferBuiltInMic.value },
    private val ambientNoiseFloorOffsetDbProvider: () -> Float = { com.example.util.AppSettingsManager.ambientNoiseFloorOffsetDbState.value },
    private val isTtsSpeakingProvider: () -> Boolean = { false },
    private val onDiagnosticTrace: (stage: String, details: String) -> Unit = { _, _ -> },
    private val onNonSilenceRecognitionError: (errorCode: Int, errorLabel: String, isDictating: Boolean) -> Unit = { _, _, _ -> },
    private val onKeywordBoundaryTranscript: (candidates: List<String>, isDictationSegment: Boolean, stabilizationSource: TranscriptStabilizationSource) -> Boolean = { _, _, _ -> false },
    private val postWakeListeningTimeoutMsProvider: () -> Long = {
        com.example.util.AppSettingsManager.getPostWakeListeningTimeoutMs(context)
    },
    private val onPostWakeListeningTimeoutRevertedToIdle: () -> Unit = {}
) {

    fun isTtsOrStreamingPlaying(): Boolean =
        _speechPipelineState.value == SpeechPipelineState.TTS_PLAYING_AND_SETTLING || isTtsSpeakingProvider()

    companion object {
        private const val TAG = "SpeechRecCoordinator"

        /** Minimum required debounce delay (1500ms) before standard non-silence automatic restart attempts. */
        const val MIN_RESTART_DEBOUNCE_MS = 1500L

        /** Default debounced delay (1800ms) between recognition cycles in continuous mode. */
        const val DEFAULT_RESTART_DEBOUNCE_MS = 1800L

        /** Graceful rollover delay (150ms) when restarting after standard silence timeouts (ERROR_SPEECH_TIMEOUT=6 / ERROR_NO_MATCH=7). */
        const val SILENCE_TIMEOUT_ROLLOVER_DELAY_MS = 150L

        /** Diagnostic trace reason logged when scheduling a graceful rollover after silence timeout. */
        const val REASON_SILENCE_TIMEOUT_LOOP = "silence_timeout_loop"

        /** Diagnostic trace reason logged when continuing in-chat dictation across a mid-sentence breath or pause. */
        const val REASON_DICTATION_PHRASE_CONTINUATION = "dictation_phrase_continuation"

        /** Strict cap on the fixed-size ArrayDeque ring buffer for recent HUD transitions. */
        const val MAX_RECENT_TRANSITIONS = 5

        /** Maximum number of diagnostic transition/trace entries exported in a clipboard report to prevent Binder TransactionTooLargeException. */
        const val MAX_DIAGNOSTIC_REPORT_ENTRIES = 100

        /** Hard character ceiling on any clipboard export string to stay safely within Android Binder IPC limits. */
        const val MAX_CLIPBOARD_CHARS = 120_000

        /** Legacy constant retained for binary/source compatibility; silence timeouts now roll over indefinitely. */
        const val DEFAULT_MAX_IDLE_TIMEOUT_RESTARTS = 3

        /** Maximum consecutive non-timeout errors before switching to silent PCM fallback. */
        const val DEFAULT_MAX_TRANSIENT_ERROR_RESTARTS = 3

        /** Safety timeout to guarantee STREAM_SYSTEM is unmuted even if onReadyForSpeech never fires. */
        const val SYSTEM_STREAM_UNMUTE_WATCHDOG_MS = 600L

        /** True end-of-speech silence window (5500ms = 5.5 seconds) before in-chat dictation stops listening and auto-sends. */
        const val DICTATION_TRUE_SILENCE_TIMEOUT_MS = 5500L

        /** Minimum silence threshold floor (2500ms = 2.5 seconds) before finalizing partial speech in standard hands-free dictation (never 200ms). */
        const val MIN_PARTIAL_SILENCE_FINALIZE_MS = 2500L

        /** Trailing silence debounce window (5500ms = 5.5 seconds) aligned with soft-spoken mid-sentence pauses so speech is never clipped early. */
        const val TRAILING_SILENCE_DEBOUNCE_MS = 5500L

        /** In-chat dictation possibly-complete silence grace period (5500ms = 5.5 seconds) so soft-spoken pauses don't prematurely cut off speech. */
        const val DICTATION_POSSIBLY_COMPLETE_SILENCE_LENGTH_MS = 5500L

        /** In-chat dictation complete silence grace period (6500ms = 6.5 seconds) so soft-spoken pauses don't prematurely cut off speech. */
        const val DICTATION_COMPLETE_SILENCE_LENGTH_MS = 6500L

        /** Single cooldown delay (500ms) before handing off back to passive PCM spotter monitoring after ERROR_CLIENT(5) during dictation or post-onEndOfSpeech. */
        const val ERROR_CLIENT_DICTATION_COOLDOWN_MS = 500L

        /** Required 500ms debounce window before re-arming SpeechRecognizer on AUDIOFOCUS_GAIN. */
        const val AUDIOFOCUS_GAIN_REARM_DEBOUNCE_MS = 500L

        /** Fast 150ms settle window for windowFocus transitions to eliminate 1500ms focus-return dead zones. */
        const val WINDOW_FOCUS_DEBOUNCE_MS = 150L

        /** Strict 15-second Time-To-First-Token (TTFT) & pre-stream network/processing watchdog timeout. */
        const val PROCESSING_WATCHDOG_TIMEOUT_MS = 15_000L

        /** Maximum total streaming duration (60 seconds) once the first chunk arrives from Gemini. */
        const val STREAMING_TOTAL_TIMEOUT_MS = 60_000L

        /** Maximum inactivity gap (10 seconds) allowed between consecutive streaming chunks once streaming has started. */
        const val STREAMING_INACTIVITY_TIMEOUT_MS = 10_000L

        /** Settling delay (250ms) when handing off microphone capture across Bluetooth SCO / headset route changes. */
        const val BLUETOOTH_ROUTE_SETTLE_DELAY_MS = 250L

        /** Debounce window (200ms, within 150-250ms) to coalesce rapid Bluetooth SCO disconnect bursts before mic re-bind. */
        const val SCO_DISCONNECT_DEBOUNCE_MS = 200L

        /** Post-debounce settle delay (150ms) before starting built-in mic capture after SCO debounce completes (200ms + 150ms = 350ms total). */
        const val SCO_DISCONNECT_POST_DEBOUNCE_FALLBACK_DELAY_MS = 150L

        /** Single debounced fallback delay (350ms) on default mic route after Bluetooth SCO disconnects (state=0) in PASSIVE_LISTENING. */
        const val SCO_DISCONNECT_DEFAULT_ROUTE_FALLBACK_DELAY_MS = 350L

        /** Diagnostic trace reason logged when scheduling the default-route fallback after Bluetooth SCO state=0 disconnect. */
        const val REASON_SCO_DISCONNECT_DEFAULT_ROUTE_FALLBACK = "sco_disconnect_default_route_fallback"

        /** Maximum consecutive fast-rollover rate-limiter bypasses allowed for dictation_phrase_continuation before enforcing debounce/finalization. */
        const val MAX_DICTATION_CONTINUATION_BYPASSES = 20

        /** Hard ceiling on SpeechRecognizer instance recreations within RAPID_RECREATION_WINDOW_MS so error storms can never loop to 45+. */
        const val MAX_RAPID_RECOGNIZER_RECREATIONS = 8

        /** Rolling time window (15 seconds) for MAX_RAPID_RECOGNIZER_RECREATIONS enforcement. */
        const val RAPID_RECREATION_WINDOW_MS = 15_000L

        /** Single bounded recovery delay (1800ms) after CB_ON_ERROR_CLIENT_TRANSIENT_FOCUS_SKIP. */
        const val TRANSIENT_FOCUS_RECOVERY_DELAY_MS = 1800L

        /** Main-looper binder settle delay (180ms) after CB_ON_RESULTS_POST_DISPATCH unwinds (and on ERROR_CLIENT(5) dictation retry) before binding a fresh dictation session. */
        const val WAKE_TO_DICTATION_SETTLE_DELAY_MS = 180L

        /** Diagnostic trace reason logged when force-rearming passive capture on SERVICE_RESUMED_AFTER_UI_MIC. */
        const val REASON_SERVICE_RESUMED_AFTER_UI_MIC = "service_resumed_after_ui_mic"

        /** Unplugged battery percentage threshold (<= 15%) at which passive wake-word listening pauses to preserve power. */
        const val CRITICAL_BATTERY_PAUSE_THRESHOLD_PCT = 15

        /** Mandatory runtime dictation silence floor (2500ms = 2.5s) whenever silence detection is enabled (> 0ms). */
        const val MIN_RUNTIME_DICTATION_SILENCE_FLOOR_MS = 2500L

        /** Watchdog timeout (8000ms = 8s) for hung/stalled dictation sessions without speech onset or partial progress. */
        const val MID_SPEECH_STALL_WATCHDOG_MS = 8000L

        /** Consecutive zero-RMS silence cycles (~10s) before resetting AudioManager.MODE_NORMAL and recreating SpeechRecognizer. */
        const val ACOUSTIC_LIVENESS_ZERO_RMS_MAX_CYCLES = 2

        /**
         * Enforces the 2500ms runtime silence floor for any positive silence threshold (`> 0L`),
         * while preserving `0L` as Manual Send / Off (and keeping the 1500ms schema floor intact).
         */
        @JvmStatic
        fun clampRuntimeDictationSilenceThresholdMs(rawMs: Long): Long {
            return if (rawMs <= 0L) 0L else maxOf(rawMs, MIN_RUNTIME_DICTATION_SILENCE_FLOOR_MS)
        }

        private val srTraceCompanionLock = Any()
        private val srTraceCompanionRingBuffer = ArrayDeque<String>(MAX_DIAGNOSTIC_REPORT_ENTRIES)

        internal fun appendCompanionSrTrace(entry: String) {
            synchronized(srTraceCompanionLock) {
                while (srTraceCompanionRingBuffer.size >= MAX_DIAGNOSTIC_REPORT_ENTRIES) {
                    srTraceCompanionRingBuffer.removeFirst()
                }
                srTraceCompanionRingBuffer.addLast(entry)
            }
        }

        internal fun clearCompanionSrTrace() {
            synchronized(srTraceCompanionLock) {
                srTraceCompanionRingBuffer.clear()
            }
        }

        /**
         * Thread-safe snapshot of the bounded global `[SR-Trace]` ring buffer (max [MAX_DIAGNOSTIC_REPORT_ENTRIES] entries)
         * surfaced in the HUD and [DiagnosticsUnifiedLogExporter].
         */
        @JvmStatic
        fun getLatestSrTraceRingBufferSnapshot(maxEntries: Int = MAX_DIAGNOSTIC_REPORT_ENTRIES): List<String> {
            val safeLimit = maxEntries.coerceIn(1, MAX_DIAGNOSTIC_REPORT_ENTRIES)
            return synchronized(srTraceCompanionLock) {
                srTraceCompanionRingBuffer.toList().takeLast(safeLimit)
            }
        }

        fun errorCodeToString(error: Int): String = when (error) {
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

        /**
         * Inspects [rawTranscript] for a leading wake phrase (such as "Hey Jimmy", "Hey Gemini",
         * or any phrase in [customWakeWords]), strips the matched wake phrase prefix cleanly,
         * and returns `(detectedWakePhrase, strippedTranscript)`.
         */
        fun extractWakeTriggeredTranscript(
            rawTranscript: String,
            customWakeWords: Collection<String> = emptyList()
        ): Pair<Boolean, String> {
            val trimmed = rawTranscript.trim()
            if (trimmed.isBlank()) return false to ""
            val stripped = AudioCommandSanitizer.stripWakeWordTrigger(
                rawText = trimmed,
                customWakeWords = customWakeWords
            )
            val hadWakePrefix = !stripped.equals(trimmed, ignoreCase = true) ||
                AudioCommandSanitizer.isPureWakeWordTrigger(trimmed, customWakeWords)
            return hadWakePrefix to stripped
        }

        /**
         * Extracts `(matchedWakePhrase, strippedTrailingPrompt)` when [rawTranscript] starts with
         * a configured or built-in wake word. Returns `null` if no wake word prefix is present,
         * or if the transcript is a dedicated voice navigation/action command ("open chat", "open history",
         * "show history", "open settings", etc.) so it is routed via in-app NavController instead of chat send.
         */
        private fun normalizePhraseForCompoundCheck(raw: String): String =
            raw.trim()
                .lowercase(java.util.Locale.ROOT)
                .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()

        fun hasPendingCompoundWakePrefix(
            rawTranscript: String,
            customWakeWords: Collection<String> = emptyList()
        ): Boolean {
            val normTranscript = normalizePhraseForCompoundCheck(rawTranscript)
            if (normTranscript.isBlank()) return false
            val normCandidates = customWakeWords
                .asSequence()
                .map { normalizePhraseForCompoundCheck(it) }
                .filter { it.isNotBlank() }
                .distinct()
                .toList()
            val exactMatches = normCandidates.filter { normTranscript.startsWith(it) }
            val longestMatchLen = exactMatches.maxOfOrNull { it.length } ?: return false
            return normCandidates.any { compound ->
                compound.length > longestMatchLen &&
                    compound.startsWith(normTranscript)
            }
        }

        fun extractMatchedWakeWordAndPrompt(
            rawTranscript: String,
            customWakeWords: Collection<String> = emptyList()
        ): Pair<String, String>? {
            val trimmed = rawTranscript.trim()
            if (trimmed.isBlank()) return null
            if (AudioCommandSanitizer.isVoiceHistoryNavigationCommand(trimmed, customWakeWords) ||
                VoiceCommandDispatcher.isStandaloneNavigationOrActionCommand(trimmed, customWakeWords)
            ) {
                return null
            }
            val (detected, stripped) = extractWakeTriggeredTranscript(trimmed, customWakeWords)
            if (!detected) return null
            val matchedCandidate = customWakeWords
                .filter { it.isNotBlank() }
                .sortedByDescending { it.length }
                .firstOrNull { trimmed.lowercase().startsWith(it.trim().lowercase()) }
                ?: "Hey Gemini"
            return matchedCandidate to stripped.trim()
        }
    }

    private val appContext: Context = context.applicationContext
    private val audioManager: AudioManager? =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val serviceBridgeScope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val coordinatorBridgeToken: Long = WakeWordVoiceService.allocateCoordinatorBridgeToken()
    private val initialGlobalSessionId: Long = WakeWordVoiceService.allocateCoordinatorSessionId()

    private var restartJob: Job? = null
    @Volatile
    private var pendingRestartReason: String? = null
    @Volatile
    private var isDestroyedInstance: Boolean = false
    private var windowFocusDebounceJob: Job? = null
    private var unmuteWatchdogJob: Job? = null
    private var trailingSilenceDebounceJob: Job? = null
    private var dictationSilenceTimerJob: Job? = null
    private var processingWatchdogJob: Job? = null
    private var transientFocusRecoveryJob: Job? = null
    private var wakeHandoffSettleJob: Job? = null
    private var scoDisconnectDebounceJob: Job? = null
    private var dictationSilencePromptJob: Job? = null
    private var midSpeechStallWatchdogJob: Job? = null
    private var speechBoundary250msJob: Job? = null
    private var postWakeIdleTimeoutJob: Job? = null
    @Volatile
    private var activePostWakeSessionStartedAtMs: Long = 0L
    @Volatile
    private var sawSpeechDuringPostWakeSession: Boolean = false
    private val _isPostWakeListeningTimeoutActive = MutableStateFlow(false)
    val isPostWakeListeningTimeoutActive: StateFlow<Boolean> = _isPostWakeListeningTimeoutActive.asStateFlow()
    @Volatile
    var scoDisconnectDebounceCount: Int = 0
        private set
    private val activeSessionId = java.util.concurrent.atomic.AtomicLong(initialGlobalSessionId)
    val currentActiveSessionId: Long
        get() = activeSessionId.get()
    @Volatile
    private var boundListenerSessionId: Long = initialGlobalSessionId

    private fun nextGlobalSessionId(): Long =
        WakeWordVoiceService.allocateCoordinatorSessionId().also { activeSessionId.set(it) }

    fun isPausedOrHaltedForRestart(): Boolean =
        isDestroyedInstance ||
            isIntentionallyPaused ||
            manualStopLatched.get() ||
            isAsleep ||
            handsFreeSuspendedForStopSendOrTts.get() ||
            WakeWordVoiceService.isHandsFreeSuspendedForStopSendOrTts ||
            WakeWordVoiceService.isSleepModeGlobal.value ||
            WakeWordVoiceService.isBatterySaverPausedGlobal.value

    internal val manualStopLatched = java.util.concurrent.atomic.AtomicBoolean(false)
    internal val handsFreeSuspendedForStopSendOrTts = java.util.concurrent.atomic.AtomicBoolean(false)
    val isHandsFreeSuspendedForStopSendOrTts: Boolean
        get() = handsFreeSuspendedForStopSendOrTts.get() ||
            WakeWordVoiceService.isHandsFreeSuspendedForStopSendOrTts
    @Volatile
    internal var dictationSilenceWindowStartMs: Long = 0L
    @Volatile
    var isWakeHandoffLatched: Boolean = false
        internal set
    @Volatile
    var isManualHoldActive: Boolean = false
        private set
    private val _isManualHoldActiveFlow = MutableStateFlow(false)
    val isManualHoldActiveFlow: StateFlow<Boolean> = _isManualHoldActiveFlow.asStateFlow()
    @Volatile
    var isTurnProcessingLocked: Boolean = false
        internal set
    private val _isDictationSilencePromptActive = MutableStateFlow(false)
    val isDictationSilencePromptActive: StateFlow<Boolean> = _isDictationSilencePromptActive.asStateFlow()
    private val _dictationSilencePromptThresholdMs = MutableStateFlow(0L)
    val dictationSilencePromptThresholdMs: StateFlow<Long> = _dictationSilencePromptThresholdMs.asStateFlow()
    private var dictationInPlaceTransitionAtMs: Long = 0L
    private var lastWakeHandoffDictationStartAtMs: Long = 0L
    @Volatile
    var isRecognizerSessionActive: Boolean = false
        internal set
    @Volatile
    var isDispatchingOnResults: Boolean = false
        internal set
    @Volatile
    var lastOnResultsCompletedAtMs: Long = 0L
        internal set
    @Volatile
    var isWaitingForFocusRecovery: Boolean = false
        internal set
    @Volatile
    var consecutiveDictationContinuationBypasses: Int = 0
        internal set
    private var rapidRecreationWindowStartMs: Long = 0L
    var rapidRecreationWindowCount: Int = 0
        private set
    @Volatile
    var lastEndOfSpeechEpochMs: Long = 0L
        internal set
    @Volatile
    var lastDictationSpeechActivityEpochMs: Long = 0L
        internal set
    @Volatile
    var consecutiveZeroRmsCycles: Int = 0
        private set
    @Volatile
    var acousticLivenessWatchdogResetCount: Int = 0
        private set
    @Volatile
    private var sawNonZeroRmsInCurrentCycle: Boolean = false
    @Volatile
    private var hasActiveLivenessCycle: Boolean = false
    private val accumulatedDictationSegments: MutableList<String> = mutableListOf()
    private var lastPartialCandidates: List<String> = emptyList()
    private var lastPartialFinalizedText: String = ""
    private var lastPartialFinalizedAtMs: Long = 0L

    fun clearWakeHandoffLatch(reason: String = "explicit_clear") {
        val wasLatched = isWakeHandoffLatched || wakeHandoffSettleJob?.isActive == true
        wakeHandoffSettleJob?.cancel()
        wakeHandoffSettleJob = null
        isWakeHandoffLatched = false
        WakeWordVoiceService.isWakeLatchActive = WakeWordVoiceService.isViewModelWakeHandoffInProgress
        if (wasLatched) {
            Timber.tag(TAG).d("Cleared wake handoff latch (reason=%s)", reason)
        }
    }

    /**
     * Cancels any pending `SCHEDULE_RESTART_QUEUED` (`restartJob`) and `WAKE_TO_DICTATION_HANDOFF`
     * (`wakeHandoffSettleJob` / `isWakeHandoffLatched`) jobs BEFORE pausing or tearing down
     * the background recognizer when `extSrActive` (in-chat UI dictation) is acquired.
     */
    fun cancelPendingTimersBeforeExternalSrAcquire(reason: String = "ui_dictation_acquire") {
        if (isDestroyedInstance) return
        val hadRestartJob = restartJob?.isActive == true
        val hadWakeHandoff = isWakeHandoffLatched || wakeHandoffSettleJob?.isActive == true
        restartJob?.cancel()
        restartJob = null
        pendingRestartReason = null
        scoDisconnectDebounceJob?.cancel()
        scoDisconnectDebounceJob = null
        if (hadWakeHandoff) {
            clearWakeHandoffLatch(reason = "ext_sr_acquire:$reason")
        } else {
            wakeHandoffSettleJob?.cancel()
            wakeHandoffSettleJob = null
            isWakeHandoffLatched = false
        }
        if (hadRestartJob || hadWakeHandoff) {
            recordTrace(
                "CANCEL_PENDING_TIMERS_BEFORE_EXT_SR",
                "reason=$reason cancelledRestartJob=$hadRestartJob cancelledWakeHandoff=$hadWakeHandoff"
            )
        }
    }

    /**
     * Resumes passive wake `startListening()` when `SERVICE_RESUMED_AFTER_UI_MIC` fires after `extSrActive`
     * clears. Evaluates actual hardware capture state (`!_isListening.value && !isIntentionallyPaused && !isAsleep`)
     * rather than skipping because `isActivelyOwningForegroundMic == true`, logs `SERVICE_RESUMED_FORCE_REARM`,
     * and reuses the healthy recognizer instance so `recognizerRecreationCount` stays bounded.
     */
    fun resumePassiveListeningAfterUiMic(): Boolean {
        if (isDestroyedInstance || manualStopLatched.get() || handsFreeSuspendedForStopSendOrTts.get()) return false
        val passiveConfigured = isContinuousModeEnabled() ||
            isPassiveWakeListeningEnabled() ||
            isPassiveWakeSessionActive ||
            computeCurrentSpeechLoopUiState() == SpeechLoopUiState.PASSIVE_LISTENING
        if (!passiveConfigured ||
            isInChatDictationMode ||
            isProcessing ||
            isIntentionallyPaused ||
            isAsleep ||
            WakeWordVoiceService.isSleepModeGlobal.value ||
            WakeWordVoiceService.isHandsFreeSuspendedForStopSendOrTts ||
            _isCriticallyLowBatteryPaused.value ||
            _isListening.value
        ) {
            return false
        }
        isInputFocusPaused = false
        isWaitingForFocusRecovery = false
        isPassiveWakeSessionActive = true
        lastStartAttemptEpochMs = 0L
        recordTrace(
            "SERVICE_RESUMED_FORCE_REARM",
            "listening=${_isListening.value} coordinatorOwnsMic=$isActivelyOwningForegroundMic recreations=$recognizerRecreationCount"
        )
        return startListening(
            userInitiated = false,
            bypassRateLimit = true,
            reason = REASON_SERVICE_RESUMED_AFTER_UI_MIC
        )
    }

    /**
     * Enables or disables explicit manual hold / floating-window manual override (`isManualHoldActive`).
     * While `true`, disables the dictation continuation segment cap completely and forces
     * `bypassRateLimit = true` (`safeDelayMs = 0L`) so continuous dictation never stalls or cuts off.
     */
    fun setManualHoldActive(active: Boolean, reason: String = "manual_hold_state_change") {
        val changed = isManualHoldActive != active || _isManualHoldActiveFlow.value != active
        isManualHoldActive = active
        _isManualHoldActiveFlow.value = active
        WakeWordVoiceService.setManualMicPriorityOverrideActive(active)
        if (active) {
            isIntentionallyPaused = false
            isInputFocusPaused = false
            consecutiveDictationContinuationBypasses = 0
            dictationSilenceTimerJob?.cancel()
            dictationSilenceTimerJob = null
            trailingSilenceDebounceJob?.cancel()
            trailingSilenceDebounceJob = null
            lastStartAttemptEpochMs = 0L
        }
        if (changed) {
            recordTrace("SET_MANUAL_HOLD_ACTIVE", "active=$active reason=$reason")
            refreshMutexSnapshotFlow()
        }
    }

    private fun clearDictationSilencePromptInternal(notifyCallback: Boolean = true) {
        dictationSilencePromptJob?.cancel()
        dictationSilencePromptJob = null
        dictationSilenceWindowStartMs = 0L
        val wasActive = _isDictationSilencePromptActive.value || _dictationSilencePromptThresholdMs.value != 0L
        if (wasActive) {
            _isDictationSilencePromptActive.value = false
            _dictationSilencePromptThresholdMs.value = 0L
            if (notifyCallback) {
                runCatching { onDictationSilencePromptChanged(false, 0L) }
            }
        }
    }

    /**
     * Suspends or resumes background hands-free auto-restart around Stop Mic, Send dispatch,
     * and TTS playback so system chimes or `"send"` prompts are never self-dictated.
     */
    fun setHandsFreeSuspendedForStopSendOrTts(
        suspended: Boolean,
        reason: String = "stop_send_tts_guard"
    ) {
        handsFreeSuspendedForStopSendOrTts.set(suspended)
        WakeWordVoiceService.setHandsFreeSuspendedForStopSendOrTts(suspended, reason)
        if (suspended) {
            restartJob?.cancel()
            restartJob = null
            pendingRestartReason = null
            wakeHandoffSettleJob?.cancel()
            wakeHandoffSettleJob = null
            isWakeHandoffLatched = false
        }
        recordTrace(
            "SET_HANDS_FREE_SUSPENDED_STOP_SEND_TTS",
            "suspended=$suspended reason=$reason sessionId=${activeSessionId.get()}"
        )
        refreshMutexSnapshotFlow()
    }

    /**
     * Unconditional hard teardown shared by Stop Mic, Red X cancel, and Gboard/IME handover:
     * 1. Atomically increments [activeSessionId] and latches [manualStopLatched] so late binder callbacks drop silently.
     * 2. Cancels all continuation, restart, silence, wake-handoff, and stall timers.
     * 3. Invokes `cancel()` and `destroy()` on the active [SpeechRecognizer] instance.
     * 4. Synchronously forces `listening = false` and `extSrActive = false` in coordinator and service state.
     */
    fun hardTeardownRecognitionSession(
        reason: String = "manual_hard_teardown",
        preserveAccumulatedSegments: Boolean = false,
        suspendHandsFree: Boolean = false,
        activePartialHint: String? = null,
        skipWatchdogSelfCancel: Boolean = false
    ): String {
        val invalidatedSessionId = nextGlobalSessionId()
        boundListenerSessionId = -1L
        manualStopLatched.set(true)
        if (suspendHandsFree) {
            handsFreeSuspendedForStopSendOrTts.set(true)
            WakeWordVoiceService.setHandsFreeSuspendedForStopSendOrTts(true, reason)
        }
        val preservedTranscript = if (preserveAccumulatedSegments) {
            val pendingPartial = activePartialHint?.trim()?.takeIf { it.isNotBlank() }
                ?: lastPartialCandidates.firstOrNull()
            buildCombinedDictationTranscript(pendingPartial)
        } else {
            ""
        }

        if (skipWatchdogSelfCancel) {
            midSpeechStallWatchdogJob = null
        } else {
            cancelMidSpeechStallWatchdog()
        }
        windowFocusDebounceJob?.cancel()
        windowFocusDebounceJob = null
        transientFocusRecoveryJob?.cancel()
        transientFocusRecoveryJob = null
        restartJob?.cancel()
        restartJob = null
        pendingRestartReason = null
        scoDisconnectDebounceJob?.cancel()
        scoDisconnectDebounceJob = null
        wakeHandoffSettleJob?.cancel()
        wakeHandoffSettleJob = null
        isWakeHandoffLatched = false
        trailingSilenceDebounceJob?.cancel()
        trailingSilenceDebounceJob = null
        speechBoundary250msJob?.cancel()
        speechBoundary250msJob = null
        postWakeIdleTimeoutJob?.cancel()
        postWakeIdleTimeoutJob = null
        activePostWakeSessionStartedAtMs = 0L
        sawSpeechDuringPostWakeSession = false
        _isPostWakeListeningTimeoutActive.value = false
        dictationSilenceTimerJob?.cancel()
        dictationSilenceTimerJob = null
        clearDictationSilencePromptInternal(notifyCallback = true)

        synchronized(accumulatedDictationSegments) {
            accumulatedDictationSegments.clear()
        }
        lastPartialCandidates = emptyList()
        lastDictationSpeechActivityEpochMs = 0L
        consecutiveDictationContinuationBypasses = 0
        dictationInPlaceTransitionAtMs = 0L
        lastWakeHandoffDictationStartAtMs = 0L

        isManualHoldActive = false
        _isManualHoldActiveFlow.value = false
        val wasDictatingBefore = isInChatDictationMode
        isInChatDictationMode = false
        _isDictating.value = false
        isIntentionallyPaused = true
        isPassiveWakeSessionActive = false
        isWaitingForFocusRecovery = false
        if (!suspendHandsFree) {
            cancelProcessingWatchdog(reason = "hard_teardown:$reason")
            isProcessing = false
            isTurnProcessingLocked = false
            _speechPipelineState.value = SpeechPipelineState.IDLE
        }
        isRecognizerSessionActive = false
        hasActiveLivenessCycle = false
        sawNonZeroRmsInCurrentCycle = false
        consecutiveZeroRmsCycles = 0
        _isListening.value = false
        _liveRmsDb.value = 0f
        resetWaveformHistory()

        WakeWordVoiceService.setManualMicPriorityOverrideActive(false)
        WakeWordVoiceService.isForegroundCoordinatorListening = false
        WakeWordVoiceService.isForegroundCoordinatorOwningMic = false
        WakeWordVoiceService.lastSameProcessSpeechRecognizerStartEpochMs = 0L
        WakeWordVoiceService.setExternalSpeechRecognizerActive(
            active = false,
            cancelPendingCoordinatorTimers = false
        )
        AudioStateMediator.updateMicOwner(
            if (suspendHandsFree) VoiceMicOwner.TTS_YIELD else VoiceMicOwner.NONE
        )
        restoreSystemStreamAfterStartChime()

        val hadRecognizerBeforeTeardown = WakeWordVoiceService.hasActiveServiceSpeechRecognizer
        WakeWordVoiceService.destroyCoordinatorSpeechRecognizer(
            reason = "hard_teardown:$reason",
            markPaused = true
        )

        if (wasDictatingBefore && _activeAudioRouteTarget.value != AudioRouteTarget.MAIN_CHAT) {
            _activeAudioRouteTarget.value = AudioRouteTarget.MAIN_CHAT
            routedPartialCallback = null
            routedFinalCallback = null
        }

        recordTrace(
            "HARD_TEARDOWN_SESSION",
            "reason=$reason sessionId=$invalidatedSessionId preserveDraft=$preserveAccumulatedSegments suspendHandsFree=$suspendHandsFree listening=false extSrActive=false hadRecognizer=$hadRecognizerBeforeTeardown"
        )
        refreshMutexSnapshotFlow()
        if (wasDictatingBefore) {
            runCatching { onDictationModeExited() }
        }
        return preservedTranscript
    }

    private fun isSessionTokenActiveForCallbacks(expectedSessionId: Long = boundListenerSessionId): Boolean {
        if (isDestroyedInstance || manualStopLatched.get()) return false
        return expectedSessionId >= 0L && expectedSessionId == activeSessionId.get()
    }

    private fun cancelMidSpeechStallWatchdog() {
        midSpeechStallWatchdogJob?.cancel()
        midSpeechStallWatchdogJob = null
    }

    internal fun armOrResetMidSpeechStallWatchdog(reason: String = "dictation_activity") {
        cancelMidSpeechStallWatchdog()
        if (!isInChatDictationMode ||
            isManualHoldActive ||
            isAsleep ||
            isProcessing ||
            isIntentionallyPaused ||
            manualStopLatched.get()
        ) {
            return
        }
        val expectedSessionId = activeSessionId.get()
        midSpeechStallWatchdogJob = scope.launch(mainDispatcher) {
            delay(MID_SPEECH_STALL_WATCHDOG_MS)
            if (!isSessionTokenActiveForCallbacks(expectedSessionId) ||
                !isInChatDictationMode ||
                isManualHoldActive ||
                isAsleep ||
                isProcessing ||
                isIntentionallyPaused
            ) {
                return@launch
            }
            val now = clockMs()
            val lastActivity = lastDictationSpeechActivityEpochMs
            if (lastActivity > 0L && (now - lastActivity) < MID_SPEECH_STALL_WATCHDOG_MS) {
                val remaining = (MID_SPEECH_STALL_WATCHDOG_MS - (now - lastActivity)).coerceAtLeast(250L)
                delay(remaining)
            }
            if (!isSessionTokenActiveForCallbacks(expectedSessionId) ||
                !isInChatDictationMode ||
                isManualHoldActive
            ) {
                return@launch
            }
            val elapsedSinceActivity = if (lastDictationSpeechActivityEpochMs > 0L) {
                (clockMs() - lastDictationSpeechActivityEpochMs).coerceAtLeast(0L)
            } else {
                MID_SPEECH_STALL_WATCHDOG_MS
            }
            if (elapsedSinceActivity < MID_SPEECH_STALL_WATCHDOG_MS) {
                return@launch
            }
            val preserved = hardTeardownRecognitionSession(
                reason = "mid_speech_stall_watchdog_${MID_SPEECH_STALL_WATCHDOG_MS}ms:$reason",
                preserveAccumulatedSegments = true,
                suspendHandsFree = false,
                skipWatchdogSelfCancel = true
            )
            recordTrace(
                "DICTATION_STALL_WATCHDOG_RESET",
                "timeoutMs=$MID_SPEECH_STALL_WATCHDOG_MS preservedLen=${preserved.length} listening=${_isListening.value} extSrActive=${WakeWordVoiceService.isExternalSpeechRecognizerActive.value}"
            )
            if (preserved.isNotBlank()) {
                runCatching { onDictationErrorClientPartialStaged(preserved) }
            }
            onReadyStateChanged(false, "Dictation paused after ${MID_SPEECH_STALL_WATCHDOG_MS / 1000}s of silence")
        }
    }

    private fun armDictationSilencePromptTimer(resetStartTime: Boolean) {
        val rawConfiguredMs = com.example.util.AppSettingsManager.clampDictationSilenceThresholdMs(
            runCatching { dictationSilenceThresholdMsProvider() }.getOrDefault(0L)
        )
        val thresholdMs = clampRuntimeDictationSilenceThresholdMs(rawConfiguredMs)
        if (!isInChatDictationMode ||
            isAsleep ||
            isProcessing ||
            isIntentionallyPaused ||
            manualStopLatched.get() ||
            thresholdMs <= 0L
        ) {
            clearDictationSilencePromptInternal()
            return
        }
        val now = clockMs()
        if (resetStartTime || dictationSilenceWindowStartMs <= 0L) {
            dictationSilenceWindowStartMs = now
        }
        if (_isDictationSilencePromptActive.value && !resetStartTime) {
            return
        }
        dictationSilencePromptJob?.cancel()
        val elapsedMs = (now - dictationSilenceWindowStartMs).coerceAtLeast(0L)
        val remainingMs = (thresholdMs - elapsedMs).coerceAtLeast(1L)
        val expectedSessionId = activeSessionId.get()
        dictationSilencePromptJob = scope.launch(mainDispatcher) {
            delay(remainingMs)
            if (!isSessionTokenActiveForCallbacks(expectedSessionId)) {
                return@launch
            }
            val latestThresholdMs = clampRuntimeDictationSilenceThresholdMs(
                com.example.util.AppSettingsManager.clampDictationSilenceThresholdMs(
                    runCatching { dictationSilenceThresholdMsProvider() }.getOrDefault(0L)
                )
            )
            if (isInChatDictationMode &&
                !isAsleep &&
                !isProcessing &&
                !isIntentionallyPaused &&
                !manualStopLatched.get() &&
                latestThresholdMs > 0L &&
                !_isDictationSilencePromptActive.value
            ) {
                _isDictationSilencePromptActive.value = true
                _dictationSilencePromptThresholdMs.value = latestThresholdMs
                recordTrace(
                    "DICTATION_SILENCE_THRESHOLD_PROMPT",
                    "thresholdMs=$latestThresholdMs dictating=true listening=${_isListening.value}"
                )
                runCatching { onDictationSilencePromptChanged(true, latestThresholdMs) }
            }
        }
    }

    private fun resetDictationSilenceActivityOnSpeechOrInput(rearmTimer: Boolean = isInChatDictationMode) {
        dictationSilencePromptJob?.cancel()
        dictationSilencePromptJob = null
        if (_isDictationSilencePromptActive.value || _dictationSilencePromptThresholdMs.value != 0L) {
            _isDictationSilencePromptActive.value = false
            _dictationSilencePromptThresholdMs.value = 0L
            recordTrace("DICTATION_SILENCE_PROMPT_CLEARED", "rearmTimer=$rearmTimer")
            runCatching { onDictationSilencePromptChanged(false, 0L) }
        }
        if (rearmTimer && isInChatDictationMode && !isAsleep && !isProcessing && !isIntentionallyPaused && !manualStopLatched.get()) {
            dictationSilenceWindowStartMs = clockMs()
            armDictationSilencePromptTimer(resetStartTime = true)
        } else {
            dictationSilenceWindowStartMs = 0L
        }
    }

    fun dismissDictationSilencePrompt(reason: String = "user_dismissed") {
        Timber.tag(TAG).d("Dismissing dictation silence prompt (reason=%s)", reason)
        resetDictationSilenceActivityOnSpeechOrInput(rearmTimer = isInChatDictationMode)
    }

    fun notifyManualComposerActivityDuringDictation() {
        if (isInChatDictationMode) {
            markPostWakeSpeechActivity()
            lastDictationSpeechActivityEpochMs = clockMs()
            resetDictationSilenceActivityOnSpeechOrInput(rearmTimer = true)
            armOrResetMidSpeechStallWatchdog("manual_composer_input")
        }
    }

    fun armPostWakeIdleTimeout(
        explicitTimeoutMs: Long? = null,
        resetStartTime: Boolean = true
    ) {
        val rawTimeoutMs = explicitTimeoutMs ?: runCatching { postWakeListeningTimeoutMsProvider() }
            .getOrDefault(com.example.util.AppSettingsManager.DEFAULT_POST_WAKE_LISTENING_TIMEOUT_SEC * 1000L)
        val minMs = com.example.util.AppSettingsManager.MIN_POST_WAKE_LISTENING_TIMEOUT_SEC * 1000L
        val maxMs = com.example.util.AppSettingsManager.MAX_POST_WAKE_LISTENING_TIMEOUT_SEC * 1000L
        val timeoutMs = rawTimeoutMs.coerceIn(minMs, maxMs)
        if (!isInChatDictationMode || isAsleep || isProcessing || isIntentionallyPaused || manualStopLatched.get()) {
            cancelPostWakeIdleTimeout()
            return
        }
        val now = clockMs()
        if (resetStartTime || activePostWakeSessionStartedAtMs <= 0L) {
            activePostWakeSessionStartedAtMs = now
            sawSpeechDuringPostWakeSession = false
        }
        postWakeIdleTimeoutJob?.cancel()
        _isPostWakeListeningTimeoutActive.value = true
        val elapsedMs = (now - activePostWakeSessionStartedAtMs).coerceAtLeast(0L)
        val remainingMs = (timeoutMs - elapsedMs).coerceAtLeast(1L)
        val expectedSessionId = activeSessionId.get()
        postWakeIdleTimeoutJob = scope.launch(mainDispatcher) {
            delay(remainingMs)
            if (isDestroyedInstance) return@launch
            val hasBufferedSpeech = synchronized(accumulatedDictationSegments) {
                accumulatedDictationSegments.isNotEmpty()
            } || lastPartialCandidates.isNotEmpty()
            if (isInChatDictationMode &&
                !isManualHoldActive &&
                !isAsleep &&
                !isProcessing &&
                !isIntentionallyPaused &&
                !manualStopLatched.get() &&
                !sawSpeechDuringPostWakeSession &&
                !hasBufferedSpeech &&
                isSessionTokenActiveForCallbacks(expectedSessionId)
            ) {
                revertPostWakeListeningSessionToIdle(reason = "listening_timeout_${timeoutMs}ms")
            } else {
                _isPostWakeListeningTimeoutActive.value = false
            }
        }
    }

    fun markPostWakeSpeechActivity() {
        sawSpeechDuringPostWakeSession = true
        postWakeIdleTimeoutJob?.cancel()
        postWakeIdleTimeoutJob = null
        _isPostWakeListeningTimeoutActive.value = false
    }

    fun cancelPostWakeIdleTimeout() {
        postWakeIdleTimeoutJob?.cancel()
        postWakeIdleTimeoutJob = null
        activePostWakeSessionStartedAtMs = 0L
        sawSpeechDuringPostWakeSession = false
        _isPostWakeListeningTimeoutActive.value = false
    }

    internal fun revertPostWakeListeningSessionToIdle(reason: String = "post_wake_listening_timeout") {
        cancelPostWakeIdleTimeout()
        dictationSilenceTimerJob?.cancel()
        dictationSilenceTimerJob = null
        trailingSilenceDebounceJob?.cancel()
        trailingSilenceDebounceJob = null
        restartJob?.cancel()
        restartJob = null
        wakeHandoffSettleJob?.cancel()
        wakeHandoffSettleJob = null
        isWakeHandoffLatched = false
        clearDictationSilencePromptInternal(notifyCallback = true)
        synchronized(accumulatedDictationSegments) {
            accumulatedDictationSegments.clear()
        }
        lastPartialCandidates = emptyList()
        lastDictationSpeechActivityEpochMs = 0L
        isRecognizerSessionActive = false
        _isListening.value = false
        _liveRmsDb.value = 0f
        setInChatDictationMode(false, forceClearWakeLatch = true)
        WakeWordVoiceService.cancelCoordinatorSpeechSession(
            reason = reason,
            destroyInstance = false
        )
        recordTrace(
            "POST_WAKE_LISTENING_TIMEOUT_IDLE",
            "reason=$reason reverted active post-wake listening to idle"
        )
        onStatusMessage("Listening timed out — returned to idle")
        runCatching { onPostWakeListeningTimeoutRevertedToIdle() }
        refreshMutexSnapshotFlow()
    }

    fun refreshDictationSilenceThresholdConfig() {
        if (isInChatDictationMode && !isAsleep && !isProcessing) {
            val thresholdMs = clampRuntimeDictationSilenceThresholdMs(
                com.example.util.AppSettingsManager.clampDictationSilenceThresholdMs(
                    runCatching { dictationSilenceThresholdMsProvider() }.getOrDefault(0L)
                )
            )
            if (thresholdMs <= 0L) {
                clearDictationSilencePromptInternal()
            } else {
                resetDictationSilenceActivityOnSpeechOrInput(rearmTimer = true)
            }
        } else {
            clearDictationSilencePromptInternal()
        }
    }

    fun getAccumulatedDictationSegments(): List<String> = synchronized(accumulatedDictationSegments) {
        accumulatedDictationSegments.toList()
    }

    fun snapshotAccumulatedDictationSegments(): List<String> = synchronized(accumulatedDictationSegments) {
        accumulatedDictationSegments.toList()
    }

    fun restoreAccumulatedDictationSegments(snapshot: List<String>) {
        synchronized(accumulatedDictationSegments) {
            accumulatedDictationSegments.clear()
            accumulatedDictationSegments.addAll(snapshot.filter { it.isNotBlank() })
        }
        lastPartialCandidates = emptyList()
    }

    fun pauseDictationFinalizeTimersForGate() {
        dictationSilenceTimerJob?.cancel()
        dictationSilenceTimerJob = null
        trailingSilenceDebounceJob?.cancel()
        trailingSilenceDebounceJob = null
    }

    fun resumeContinuousDictationAfterGateCancel(
        snapshot: List<String>,
        reason: String = "navigation_gate_cancelled_resume"
    ) {
        restoreAccumulatedDictationSegments(snapshot)
        if (isDestroyedInstance || manualStopLatched.get() || isAsleep || isProcessing) return
        setInChatDictationMode(true, forceClearWakeLatch = false)
        isIntentionallyPaused = false
        lastDictationSpeechActivityEpochMs = clockMs()
        resetDictationSilenceActivityOnSpeechOrInput(rearmTimer = true)
        armOrResetMidSpeechStallWatchdog(reason)
        val configuredSilenceThresholdMs = clampRuntimeDictationSilenceThresholdMs(
            runCatching { dictationSilenceThresholdMsProvider() }.getOrDefault(0L).coerceAtLeast(0L)
        )
        if (!isManualHoldActive && configuredSilenceThresholdMs > 0L) {
            scheduleDictationTrueSilenceFinalize(resolveEffectiveDictationSilenceFinalizeMs())
        }
        if (!_isListening.value && !isTransientFocusLoss && !isTransientAudioFocusLoss) {
            scheduleRestart(
                delayMs = if (isManualHoldActive) 0L else SILENCE_TIMEOUT_ROLLOVER_DELAY_MS,
                reason = REASON_DICTATION_PHRASE_CONTINUATION
            )
        }
        recordTrace(
            "DICTATION_RESUMED_AFTER_GATE_CANCEL",
            "reason=$reason restoredSegments=${snapshot.size} listening=${_isListening.value}"
        )
    }

    private fun clearAccumulatedDictationState() {
        dictationSilenceTimerJob?.cancel()
        dictationSilenceTimerJob = null
        clearDictationSilencePromptInternal()
        synchronized(accumulatedDictationSegments) {
            accumulatedDictationSegments.clear()
        }
        lastDictationSpeechActivityEpochMs = 0L
        consecutiveDictationContinuationBypasses = 0
    }

    private fun appendDictationSegment(rawSegment: String) {
        val clean = rawSegment.trim()
        if (clean.isBlank()) return
        synchronized(accumulatedDictationSegments) {
            val last = accumulatedDictationSegments.lastOrNull()
            if (last != null) {
                when {
                    clean.equals(last, ignoreCase = true) -> {
                        // Identical repeat of last segment; ignore
                    }
                    clean.startsWith(last, ignoreCase = true) -> {
                        accumulatedDictationSegments[accumulatedDictationSegments.lastIndex] = clean
                    }
                    else -> {
                        accumulatedDictationSegments.add(clean)
                    }
                }
            } else {
                accumulatedDictationSegments.add(clean)
            }
        }
    }

    fun buildCombinedDictationTranscript(activePartial: String? = null): String {
        val base = synchronized(accumulatedDictationSegments) {
            accumulatedDictationSegments.joinToString(" ").trim()
        }
        val cleanPartial = activePartial?.trim().orEmpty()
        if (cleanPartial.isBlank()) return base
        if (base.isBlank()) return cleanPartial
        if (cleanPartial.equals(base, ignoreCase = true) || base.endsWith(cleanPartial, ignoreCase = true)) {
            return base
        }
        if (cleanPartial.startsWith(base, ignoreCase = true)) {
            return cleanPartial
        }
        return "$base $cleanPartial".trim()
    }

    /**
     * Resolves the effective silence threshold before finalizing partial/accumulated speech in standard
     * hands-free dictation (`isManualHoldActive == false`): matches the user's configured Dictation Silence
     * Prompt Threshold (falling back to [DICTATION_TRUE_SILENCE_TIMEOUT_MS] when Off) and strictly clamps
     * to `>= 2500ms` ([MIN_PARTIAL_SILENCE_FINALIZE_MS]), never `200ms`.
     */
    fun resolveEffectiveDictationSilenceFinalizeMs(requestedTimeoutMs: Long = 0L): Long {
        val configuredMs = clampRuntimeDictationSilenceThresholdMs(
            runCatching { dictationSilenceThresholdMsProvider() }
                .getOrDefault(0L)
                .coerceAtLeast(0L)
        )
        val baseThresholdMs = if (configuredMs > 0L) {
            configuredMs.coerceAtLeast(MIN_RUNTIME_DICTATION_SILENCE_FLOOR_MS)
        } else {
            DICTATION_TRUE_SILENCE_TIMEOUT_MS.coerceAtLeast(MIN_RUNTIME_DICTATION_SILENCE_FLOOR_MS)
        }
        return maxOf(requestedTimeoutMs, baseThresholdMs, MIN_RUNTIME_DICTATION_SILENCE_FLOOR_MS)
    }

    /**
     * Maps the user's configured Ambient Noise Floor Offset (0..24 dB, used for box fans / HVAC)
     * onto Android SpeechRecognizer's 0..10f normalized RMS scale so steady broadband background noise
     * does not trick active VAD into resetting silence timers or locking the microphone open.
     */
    fun resolveActiveVadRmsGate(): Float {
        val offsetDb = runCatching { ambientNoiseFloorOffsetDbProvider() }
            .getOrDefault(0f)
            .coerceIn(
                com.example.util.AppSettingsManager.MIN_AMBIENT_NOISE_FLOOR_OFFSET_DB,
                com.example.util.AppSettingsManager.MAX_AMBIENT_NOISE_FLOOR_OFFSET_DB
            )
        return (1.5f + (offsetDb / 24f) * 4.5f).coerceIn(1.5f, 6.0f)
    }

    /**
     * Returns `true` when [rmsdB] rises cleanly above the active VAD gate derived from the ambient
     * noise floor offset.
     */
    fun isActiveVadSpeechAboveNoiseFloor(rmsdB: Float): Boolean {
        val normalized = rmsdB.coerceIn(0f, 10f)
        return normalized >= resolveActiveVadRmsGate()
    }

    private fun scheduleDictationTrueSilenceFinalize(timeoutMs: Long = 0L) {
        dictationSilenceTimerJob?.cancel()
        if (isManualHoldActive) {
            dictationSilenceTimerJob = null
            return
        }
        val safeTimeoutMs = if (timeoutMs > 0L) timeoutMs else resolveEffectiveDictationSilenceFinalizeMs()
        dictationSilenceTimerJob = scope.launch(mainDispatcher) {
            delay(safeTimeoutMs)
            if (AudioStateMediator.isNonAuditoryNavigationGateLocked()) {
                recordTrace("DICTATION_SILENCE_FINALIZE_DEFERRED_FOR_GATE", "gateActive=true")
                return@launch
            }
            if (isInChatDictationMode && !isManualHoldActive) {
                finalizeAccumulatedDictation(reason = "dictation_true_silence_${safeTimeoutMs}ms")
            }
        }
    }

    /**
     * Finalizes any accumulated multi-segment dictation phrases + pending partial transcript,
     * exits in-chat dictation mode, and dispatches the combined message to [onFinalTranscripts].
     */
    fun finalizeAccumulatedDictation(reason: String = "manual_or_silence_finalize"): Boolean {
        val isAutoSilenceFinalize = reason.startsWith("dictation_true_silence") ||
            reason.startsWith("partial_silence_debounce")
        if (isManualHoldActive && isAutoSilenceFinalize) {
            dictationSilenceTimerJob?.cancel()
            dictationSilenceTimerJob = null
            trailingSilenceDebounceJob?.cancel()
            trailingSilenceDebounceJob = null
            recordTrace(
                "PARTIAL_SILENCE_FINALIZE_SUPPRESSED",
                "reason=$reason isManualHoldActive=true"
            )
            return false
        }
        dictationSilenceTimerJob?.cancel()
        dictationSilenceTimerJob = null
        trailingSilenceDebounceJob?.cancel()
        trailingSilenceDebounceJob = null
        restartJob?.cancel()
        restartJob = null

        val pendingPartial = lastPartialCandidates.firstOrNull()
        lastPartialCandidates = emptyList()
        val combined = buildCombinedDictationTranscript(pendingPartial)
        synchronized(accumulatedDictationSegments) {
            accumulatedDictationSegments.clear()
        }
        lastDictationSpeechActivityEpochMs = 0L

        if (combined.isBlank()) {
            setInChatDictationMode(false, forceClearWakeLatch = true)
            return false
        }

        lastPartialFinalizedText = combined
        lastPartialFinalizedAtMs = clockMs()
        recordTrace(
            "PARTIAL_SILENCE_FINALIZE",
            "reason=$reason finalizing combined=\"${combined.take(80)}\""
        )
        WakeWordVoiceService.stopListeningOnlyCoordinatorSpeechSession(reason = "finalize_accumulated_dictation:$reason")
        isRecognizerSessionActive = false
        _isListening.value = false
        val routedTarget = _activeAudioRouteTarget.value
        val dispatched = if (routedTarget != AudioRouteTarget.MAIN_CHAT && routedFinalCallback != null) {
            runCatching { routedFinalCallback?.invoke(routedTarget, combined) }
            true
        } else {
            runCatching { onFinalTranscripts(listOf(combined)) }.getOrDefault(false)
        }
        setInChatDictationMode(false, forceClearWakeLatch = true)

        val passiveOrContinuousActive = isContinuousModeEnabled() || isPassiveWakeListeningEnabled() || isPassiveWakeSessionActive
        if (!dispatched && !shouldAbortListening() && passiveOrContinuousActive) {
            scheduleDebouncedRestart(delayMs = DEFAULT_RESTART_DEBOUNCE_MS)
        } else if (!passiveOrContinuousActive && !isInChatDictationMode) {
            WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
            refreshMutexSnapshotFlow()
        }
        return dispatched
    }

    val hasPendingRestart: Boolean
        get() = restartJob?.isActive == true ||
            wakeHandoffSettleJob?.isActive == true ||
            scoDisconnectDebounceJob?.isActive == true

    val hasPendingWakeHandoffSettle: Boolean
        get() = isWakeHandoffLatched || wakeHandoffSettleJob?.isActive == true

    val hasPendingProcessingWatchdog: Boolean
        get() = processingWatchdogJob?.isActive == true

    val hasPendingWindowFocusDebounce: Boolean
        get() = windowFocusDebounceJob?.isActive == true

    val hasPendingTransientFocusRecovery: Boolean
        get() = transientFocusRecoveryJob?.isActive == true

    var recognizerRecreationCount: Int = 0
        private set

    var destroyCount: Int = 0
        private set

    val hasActiveRecognizerInstance: Boolean
        get() = WakeWordVoiceService.hasActiveServiceSpeechRecognizer

    /**
     * Window focus guard: `startListening()` and `AudioRecord.startRecording()` fallback are blocked
     * whenever `MainActivity` does not have active window focus.
     */
    @Volatile
    var isWindowFocused: Boolean = true
        private set

    /**
     * Strict transient focus loss flag: set to `true` immediately when window focus is lost
     * (`setWindowFocused(false)`) and only cleared after the 1500ms focus-gain debounce completes.
     * While `true`, `onError(ERROR_CLIENT)` returns immediately without recreating the recognizer
     * or queuing any restart.
     */
    @Volatile
    var isTransientFocusLoss: Boolean = false
        internal set

    /**
     * Transient audio focus loss flag set on `AUDIOFOCUS_LOSS_TRANSIENT` (-2) when
     * `SpeechRecognizer.cancel()` is invoked. Prevents immediate restarts and is checked on
     * `AUDIOFOCUS_GAIN` (1) before scheduling the 500ms debounced restart.
     */
    @Volatile
    var isTransientAudioFocusLoss: Boolean = false
        internal set

    /**
     * Guard flag indicating listening was intentionally paused by the user, by UI focus,
     * or by hitting the consecutive idle timeout threshold. When `true`, `startListening()`
     * is completely aborted until explicitly resumed.
     */
    @Volatile
    var isIntentionallyPaused: Boolean = false
        private set

    /**
     * Tracks whether passive listening was paused due to text input field focus.
     * Never blocks explicit in-chat dictation (`isInChatDictationMode == true`).
     */
    @Volatile
    var isInputFocusPaused: Boolean = false
        private set

    fun setInputFocusPaused(paused: Boolean) {
        isInputFocusPaused = if (isInChatDictationMode) false else paused
        refreshMutexSnapshotFlow()
    }

    /**
     * Guard flag indicating the app is in Sleep Mode (e.g., after `"Gemini, sleep"`).
     * When `true`, `startListening()` and auto-restarts are completely aborted.
     */
    @Volatile
    var isAsleep: Boolean = false
        private set

    private val _isCriticallyLowBatteryPaused = MutableStateFlow(false)
    val isCriticallyLowBatteryPaused: StateFlow<Boolean> = _isCriticallyLowBatteryPaused.asStateFlow()

    @Volatile
    private var isBatteryReceiverRegistered: Boolean = false

    private val criticalBatteryReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_BATTERY_CHANGED) return
            val level = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
            if (level < 0 || scale <= 0) return
            val pct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
            val status = intent.getIntExtra(
                android.os.BatteryManager.EXTRA_STATUS,
                android.os.BatteryManager.BATTERY_STATUS_UNKNOWN
            )
            val plugged = intent.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0)
            val isCharging = plugged != 0 ||
                status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
                status == android.os.BatteryManager.BATTERY_STATUS_FULL
            evaluateCriticalBatteryState(batteryPct = pct, isCharging = isCharging)
        }
    }

    /**
     * Evaluates device battery level & charging posture:
     * - Pauses passive wake-word detection when unplugged at `<= 15%` (deferring if an active dictation/turn is in flight).
     * - Automatically resumes passive wake-word detection when charging begins or battery exceeds `15%`.
     */
    fun evaluateCriticalBatteryState(batteryPct: Int, isCharging: Boolean) {
        if (isDestroyedInstance) return
        val criticallyLowUnplugged = batteryPct in 0..CRITICAL_BATTERY_PAUSE_THRESHOLD_PCT && !isCharging
        if (criticallyLowUnplugged) {
            if (!_isCriticallyLowBatteryPaused.value) {
                _isCriticallyLowBatteryPaused.value = true
                recordTrace(
                    "BATTERY_CRITICAL_WAKE_PAUSED",
                    "batteryPct=$batteryPct isCharging=$isCharging dictating=$isInChatDictationMode processing=$isProcessing"
                )
                if (!isInChatDictationMode && !isProcessing && _isListening.value) {
                    stopListening(markIntentionallyPaused = false)
                } else {
                    refreshMutexSnapshotFlow()
                }
            }
        } else if (_isCriticallyLowBatteryPaused.value) {
            _isCriticallyLowBatteryPaused.value = false
            recordTrace(
                "BATTERY_RECOVERED_WAKE_RESUMED",
                "batteryPct=$batteryPct isCharging=$isCharging"
            )
            refreshMutexSnapshotFlow()
            val shouldAutoResume = (isContinuousModeEnabled() || isPassiveWakeListeningEnabled() || isPassiveWakeSessionActive) &&
                !isInChatDictationMode &&
                !isIntentionallyPaused &&
                !isAsleep &&
                !WakeWordVoiceService.isSleepModeGlobal.value &&
                !isProcessing &&
                !_isListening.value
            if (shouldAutoResume) {
                lastStartAttemptEpochMs = 0L
                startListening(
                    userInitiated = false,
                    bypassRateLimit = true,
                    reason = "critical_battery_recovered_resume"
                )
            }
        }
    }

    /**
     * Guard flag indicating the app is currently processing a voice turn, generating an AI
     * response, or speaking TTS audio. When `true`, `startListening()` is completely aborted.
     */
    @Volatile
    var isProcessing: Boolean = false
        private set

    var isProcessingCommand: Boolean
        get() = isProcessing
        set(value) {
            setProcessingState(value)
        }

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    /**
     * Indicates whether the coordinator is currently running an explicit in-chat dictation session
     * initiated from the active chat composer microphone button.
     */
    @Volatile
    var isInChatDictationMode: Boolean = false
        private set

    /**
     * Tracks whether the most recent listening session was explicitly user-initiated (`true`)
     * or started as a Hands-Free / Background Wake listening loop (`false`).
     */
    @Volatile
    var userInitiated: Boolean = false
        internal set

    /**
     * Tracks whether a passive wake listening session is active (started via hands-free radar,
     * passive wake listening, or rolled over from an in-chat dictation session) and has not been
     * intentionally stopped or put to sleep.
     */
    @Volatile
    var isPassiveWakeSessionActive: Boolean = false
        internal set

    /**
     * Returns `true` when the coordinator is operating in Hands-Free or Passive Wake listening mode.
     */
    val isHandsFreeMode: Boolean
        get() = (isContinuousModeEnabled() || isPassiveWakeListeningEnabled() || isPassiveWakeSessionActive) &&
            !isInChatDictationMode &&
            !isAsleep

    /**
     * Returns `true` when either Hands-Free mode or passive wake listening is active and not asleep/paused.
     */
    val isPassiveWakeOrHandsFreeActive: Boolean
        get() = (isContinuousModeEnabled() || isPassiveWakeListeningEnabled() || isPassiveWakeSessionActive) &&
            !isAsleep &&
            !isIntentionallyPaused

    /**
     * Returns `true` when this foreground [SpeechRecognitionCoordinator] actively owns the microphone
     * session in `PASSIVE_LISTENING` (`PASSIVE_WAKE`) or `DICTATING` (`isInChatDictationMode`).
     */
    val isActivelyOwningForegroundMic: Boolean
        get() {
            if (isAsleep || isIntentionallyPaused) return false
            if (_isListening.value || isInChatDictationMode) return true
            if (!autoStartOnWindowFocus || isWaitingForFocusRecovery) return false
            val state = computeCurrentSpeechLoopUiState()
            return state == SpeechLoopUiState.PASSIVE_LISTENING || state == SpeechLoopUiState.DICTATING
        }

    private val _isDictating = MutableStateFlow(false)
    val isDictating: StateFlow<Boolean> = _isDictating.asStateFlow()

    private val _liveRmsDb = MutableStateFlow(0f)
    val liveRmsDb: StateFlow<Float> = _liveRmsDb.asStateFlow()
    val audioRmsDb: StateFlow<Float>
        get() = liveRmsDb

    private val _waveformHistory = MutableStateFlow<List<Float>>(List(32) { 0f })
    val waveformHistory: StateFlow<List<Float>> = _waveformHistory.asStateFlow()

    private val _activeAudioRouteTarget = MutableStateFlow(AudioRouteTarget.MAIN_CHAT)
    val activeAudioRouteTarget: StateFlow<AudioRouteTarget> = _activeAudioRouteTarget.asStateFlow()

    private var routedPartialCallback: ((AudioRouteTarget, String) -> Unit)? = null
    private var routedFinalCallback: ((AudioRouteTarget, String) -> Unit)? = null

    fun setAudioRouteTarget(target: AudioRouteTarget) {
        _activeAudioRouteTarget.value = target
        if (target == AudioRouteTarget.MAIN_CHAT) {
            routedPartialCallback = null
            routedFinalCallback = null
        }
    }

    internal fun pushRmsSample(rmsdB: Float) {
        val normalized = rmsdB.coerceIn(0f, 10f)
        _liveRmsDb.value = normalized
        val bar = (normalized / 10f).coerceIn(0.02f, 1f)
        _waveformHistory.update { prev ->
            (prev.drop(1) + bar).takeLast(32)
        }
    }

    internal fun resetWaveformHistory() {
        _liveRmsDb.value = 0f
        _waveformHistory.value = List(32) { 0f }
    }

    private val _errorCount = MutableStateFlow(0)
    val errorCount: StateFlow<Int> = _errorCount.asStateFlow()

    private val _traceHistory = MutableStateFlow<List<String>>(emptyList())
    val traceHistory: StateFlow<List<String>> = _traceHistory.asStateFlow()

    var consecutiveIdleTimeouts: Int = 0
        private set

    var consecutiveTransientErrors: Int = 0
        private set

    var lastStartAttemptEpochMs: Long = 0L
        private set

    enum class SpeechLoopUiState(val label: String) {
        PASSIVE_LISTENING("Passive Listening"),
        DICTATING("Dictating"),
        PROCESSING("Processing"),
        PAUSED_OR_IDLE("Paused / Idle")
    }

    enum class SpeechPipelineState(val label: String) {
        IDLE("Idle"),
        LISTENING("Listening"),
        EVALUATING_SILENCE("Evaluating Silence"),
        PROCESSING_DISPATCH("Processing Dispatch"),
        AWAITING_GEMINI("Awaiting Gemini"),
        TTS_PLAYING_AND_SETTLING("TTS Playing & Settling")
    }

    private val stateLock = Any()
    private val _speechPipelineState = MutableStateFlow(SpeechPipelineState.IDLE)
    val speechPipelineState: StateFlow<SpeechPipelineState> = _speechPipelineState.asStateFlow()

    data class AnchoredSilenceThresholds(
        val partialFloorMs: Long = MIN_PARTIAL_SILENCE_FINALIZE_MS,
        val possiblyCompleteMs: Long = 3000L,
        val completeMs: Long = 5000L,
        val anchorStateLabel: String = SpeechLoopUiState.PAUSED_OR_IDLE.name
    )

    private val _anchoredSilenceThresholds = MutableStateFlow(AnchoredSilenceThresholds())
    val anchoredSilenceThresholds: StateFlow<AnchoredSilenceThresholds> = _anchoredSilenceThresholds.asStateFlow()

    internal fun isAwaitingModelOrTtsCompletion(): Boolean {
        val pipelineState = _speechPipelineState.value
        return isProcessing ||
            isTurnProcessingLocked ||
            pipelineState == SpeechPipelineState.PROCESSING_DISPATCH ||
            pipelineState == SpeechPipelineState.AWAITING_GEMINI ||
            pipelineState == SpeechPipelineState.TTS_PLAYING_AND_SETTLING ||
            isExternalGuardBlocked()
    }

    internal fun computeAnchoredSilenceThresholds(
        forDictation: Boolean,
        anchorStateLabel: String
    ): AnchoredSilenceThresholds {
        return if (forDictation) {
            val configuredSilenceMs = clampRuntimeDictationSilenceThresholdMs(
                runCatching { dictationSilenceThresholdMsProvider() }
                    .getOrDefault(0L)
                    .coerceAtLeast(0L)
            )
            val possiblyComplete = maxOf(
                DICTATION_POSSIBLY_COMPLETE_SILENCE_LENGTH_MS,
                configuredSilenceMs,
                MIN_RUNTIME_DICTATION_SILENCE_FLOOR_MS
            )
            val complete = maxOf(
                DICTATION_COMPLETE_SILENCE_LENGTH_MS,
                if (configuredSilenceMs > 0L) configuredSilenceMs + 1000L else 0L,
                MIN_RUNTIME_DICTATION_SILENCE_FLOOR_MS
            )
            AnchoredSilenceThresholds(
                partialFloorMs = MIN_RUNTIME_DICTATION_SILENCE_FLOOR_MS,
                possiblyCompleteMs = possiblyComplete,
                completeMs = complete,
                anchorStateLabel = anchorStateLabel
            )
        } else {
            AnchoredSilenceThresholds(
                partialFloorMs = MIN_PARTIAL_SILENCE_FINALIZE_MS,
                possiblyCompleteMs = 3000L,
                completeMs = 5000L,
                anchorStateLabel = anchorStateLabel
            )
        }
    }

    internal fun reanchorSilenceThresholdsForState(
        loopState: SpeechLoopUiState = computeCurrentSpeechLoopUiState(),
        isWakeHandoff: Boolean = isWakeHandoffLatched || wakeHandoffSettleJob?.isActive == true
    ): AnchoredSilenceThresholds {
        val anchorLabel = if (isWakeHandoff) "WAKE_HANDOFF" else loopState.name
        val forDictation = isWakeHandoff ||
            loopState == SpeechLoopUiState.DICTATING ||
            isInChatDictationMode
        val anchored = computeAnchoredSilenceThresholds(
            forDictation = forDictation,
            anchorStateLabel = anchorLabel
        )
        _anchoredSilenceThresholds.value = anchored
        return anchored
    }

    data class CoordinatorDebugHudState(
        val loopState: SpeechLoopUiState = SpeechLoopUiState.PAUSED_OR_IDLE,
        val lastTransitionStage: String = "IDLE",
        val lastRateLimitBypassStatus: String = "NORMAL",
        val lastBypassReason: String? = null,
        val isRateLimiterBypassed: Boolean = false,
        val consecutiveIdleTimeouts: Int = 0,
        val consecutiveTransientErrors: Int = 0,
        val totalErrors: Int = 0,
        val recognizerRecreationCount: Int = 0,
        val isListening: Boolean = false,
        val isWindowFocused: Boolean = true,
        val isExternalSrActive: Boolean = false,
        val anchoredPartialFloorMs: Long = MIN_PARTIAL_SILENCE_FINALIZE_MS,
        val anchoredPossiblyCompleteSilenceMs: Long = 3000L,
        val anchoredCompleteSilenceMs: Long = 5000L,
        val anchoredSilenceStateLabel: String = SpeechLoopUiState.PAUSED_OR_IDLE.name,
        val recentTransitions: List<String> = emptyList()
    ) {
        val extSrActive: Boolean
            get() = isExternalSrActive
    }

    data class TransitionLogEntry(
        val timestampMs: Long = System.currentTimeMillis(),
        val stage: String,
        val formattedLine: String,
        val compactHudLine: String = formattedLine
    ) {
        override fun toString(): String = formattedLine
    }

    private val logBufferLock = Any()
    private val recentTransitionsRingBuffer = ArrayDeque<String>(MAX_RECENT_TRANSITIONS)
    private val logBuffer = ArrayDeque<TransitionLogEntry>(MAX_DIAGNOSTIC_REPORT_ENTRIES)

    @Volatile
    private var lastLoggedLoopUiState: SpeechLoopUiState? = null

    @Volatile
    private var lastTransitionStageInternal: String = "INIT"

    @Volatile
    private var lastRateLimitBypassStatusInternal: String = "NORMAL"

    @Volatile
    private var lastBypassReasonInternal: String? = null

    @Volatile
    private var isRateLimiterBypassedInternal: Boolean = false

    private val _speechLoopUiState = MutableStateFlow(SpeechLoopUiState.PAUSED_OR_IDLE)
    val speechLoopUiState: StateFlow<SpeechLoopUiState> = _speechLoopUiState.asStateFlow()

    private val _debugHudState = MutableStateFlow(CoordinatorDebugHudState())
    val debugHudState: StateFlow<CoordinatorDebugHudState> = _debugHudState.asStateFlow()

    internal fun getRecentTransitionsRingBufferSize(): Int =
        synchronized(logBufferLock) { recentTransitionsRingBuffer.size }

    /**
     * Thread-safe snapshot of the transition/trace log buffer, capped to [maxEntries] (default 100)
     * so UI / background report builders never iterate directly over a mutating [ArrayDeque].
     */
    fun getDiagnosticReportSnapshot(maxEntries: Int = MAX_DIAGNOSTIC_REPORT_ENTRIES): List<TransitionLogEntry> {
        val safeLimit = maxEntries.coerceIn(1, MAX_DIAGNOSTIC_REPORT_ENTRIES)
        return synchronized(logBufferLock) {
            logBuffer.toList().takeLast(safeLimit)
        }
    }

    fun computeCurrentSpeechLoopUiState(): SpeechLoopUiState {
        val handsFreeActive = isContinuousModeEnabled() || isPassiveWakeListeningEnabled() || isPassiveWakeSessionActive
        return when {
            isProcessing -> SpeechLoopUiState.PROCESSING
            isInChatDictationMode || pendingRestartReason == REASON_DICTATION_PHRASE_CONTINUATION -> SpeechLoopUiState.DICTATING
            isWaitingForFocusRecovery -> SpeechLoopUiState.PAUSED_OR_IDLE
            !isAsleep && !isIntentionallyPaused && (
                _isListening.value ||
                    (hasPendingRestart && handsFreeActive) ||
                    handsFreeActive
                ) -> if (handsFreeActive) SpeechLoopUiState.PASSIVE_LISTENING else SpeechLoopUiState.PAUSED_OR_IDLE
            else -> SpeechLoopUiState.PAUSED_OR_IDLE
        }
    }

    data class CoordinatorMutexSnapshot(
        val isListening: Boolean = false,
        val isWindowFocused: Boolean = true,
        val isTransientFocusLoss: Boolean = false,
        val isIntentionallyPaused: Boolean = false,
        val isProcessing: Boolean = false,
        val isProcessingCommand: Boolean = false,
        val isAsleep: Boolean = false,
        val isInChatDictationMode: Boolean = false,
        val consecutiveIdleTimeouts: Int = 0,
        val consecutiveTransientErrors: Int = 0,
        val totalErrors: Int = 0,
        val lastStartAttemptEpochMs: Long = 0L,
        val isSystemStreamMuted: Boolean = false
    )

    private val _mutexSnapshotFlow = MutableStateFlow(CoordinatorMutexSnapshot())
    val mutexSnapshotFlow: StateFlow<CoordinatorMutexSnapshot> = _mutexSnapshotFlow.asStateFlow()

    fun getMutexSnapshot(): CoordinatorMutexSnapshot {
        val windowFocusedNow = isWindowFocused && hasActiveWindowFocus()
        return CoordinatorMutexSnapshot(
            isListening = _isListening.value,
            isWindowFocused = windowFocusedNow,
            isTransientFocusLoss = isTransientFocusLoss,
            isIntentionallyPaused = isIntentionallyPaused,
            isProcessing = isProcessing,
            isProcessingCommand = isProcessing,
            isAsleep = isAsleep,
            isInChatDictationMode = isInChatDictationMode,
            consecutiveIdleTimeouts = consecutiveIdleTimeouts,
            consecutiveTransientErrors = consecutiveTransientErrors,
            totalErrors = _errorCount.value,
            lastStartAttemptEpochMs = lastStartAttemptEpochMs,
            isSystemStreamMuted = isSystemStreamMutedByCoordinator
        )
    }

    private fun syncServicePipelineGuardState(currentLoopState: SpeechLoopUiState) {
        WakeWordVoiceService.currentState = when (currentLoopState) {
            SpeechLoopUiState.PROCESSING -> WakeWordVoiceService.State.PROCESSING
            SpeechLoopUiState.DICTATING -> WakeWordVoiceService.State.DICTATING
            SpeechLoopUiState.PASSIVE_LISTENING -> WakeWordVoiceService.State.PASSIVE_LISTENING
            SpeechLoopUiState.PAUSED_OR_IDLE -> WakeWordVoiceService.State.PAUSED_OR_IDLE
        }
        WakeWordVoiceService.isWakeLatchActive =
            isWakeHandoffLatched ||
                (wakeHandoffSettleJob?.isActive == true) ||
                WakeWordVoiceService.isViewModelWakeHandoffInProgress
        WakeWordVoiceService.isInChatDictationMode = isInChatDictationMode
    }

    private fun buildDebugHudSnapshot(
        currentLoopState: SpeechLoopUiState,
        windowFocusedNow: Boolean,
        anchoredSilence: AnchoredSilenceThresholds,
        transitionsSnapshot: List<String>
    ): CoordinatorDebugHudState = CoordinatorDebugHudState(
        loopState = currentLoopState,
        lastTransitionStage = lastTransitionStageInternal,
        lastRateLimitBypassStatus = lastRateLimitBypassStatusInternal,
        lastBypassReason = lastBypassReasonInternal,
        isRateLimiterBypassed = isRateLimiterBypassedInternal,
        consecutiveIdleTimeouts = consecutiveIdleTimeouts,
        consecutiveTransientErrors = consecutiveTransientErrors,
        totalErrors = _errorCount.value,
        recognizerRecreationCount = recognizerRecreationCount,
        isListening = _isListening.value,
        isWindowFocused = windowFocusedNow,
        isExternalSrActive = WakeWordVoiceService.isExternalSpeechRecognizerActive.value,
        anchoredPartialFloorMs = anchoredSilence.partialFloorMs,
        anchoredPossiblyCompleteSilenceMs = anchoredSilence.possiblyCompleteMs,
        anchoredCompleteSilenceMs = anchoredSilence.completeMs,
        anchoredSilenceStateLabel = anchoredSilence.anchorStateLabel,
        recentTransitions = transitionsSnapshot
    )

    private fun refreshMutexSnapshotFlow() {
        val windowFocusedNow = isWindowFocused && hasActiveWindowFocus()
        val currentLoopState = computeCurrentSpeechLoopUiState()
        val anchoredSilence = reanchorSilenceThresholdsForState(loopState = currentLoopState)
        val previousLoopState = lastLoggedLoopUiState
        if (previousLoopState != null && previousLoopState != currentLoopState) {
            lastLoggedLoopUiState = currentLoopState
            recordTrace(
                "SPEECH_LOOP_UI_STATE_TRANSITION",
                "prev=${previousLoopState.name} next=${currentLoopState.name} wakeHandoff=${isWakeHandoffLatched || wakeHandoffSettleJob?.isActive == true} silenceThresholds=${anchoredSilence.partialFloorMs}/${anchoredSilence.possiblyCompleteMs}/${anchoredSilence.completeMs}ms"
            )
            return
        } else if (previousLoopState == null) {
            lastLoggedLoopUiState = currentLoopState
        }
        syncServicePipelineGuardState(currentLoopState)
        WakeWordVoiceService.isForegroundCoordinatorListening = _isListening.value
        WakeWordVoiceService.isForegroundCoordinatorOwningMic =
            !isAsleep && !isIntentionallyPaused && (
                _isListening.value ||
                    isInChatDictationMode ||
                    (autoStartOnWindowFocus && !isWaitingForFocusRecovery && (
                        currentLoopState == SpeechLoopUiState.PASSIVE_LISTENING ||
                            currentLoopState == SpeechLoopUiState.DICTATING
                        ))
                )
        _speechLoopUiState.value = currentLoopState
        _mutexSnapshotFlow.value = getMutexSnapshot()
        val transitionsSnapshot = synchronized(logBufferLock) {
            recentTransitionsRingBuffer.toList()
        }
        _debugHudState.value = buildDebugHudSnapshot(
            currentLoopState = currentLoopState,
            windowFocusedNow = windowFocusedNow,
            anchoredSilence = anchoredSilence,
            transitionsSnapshot = transitionsSnapshot
        )
        VoiceCrashlyticsMonitor.setVoiceCustomKey("voice_loop_state", currentLoopState.name)
        VoiceCrashlyticsMonitor.setVoiceCustomKey("audio_route_target", _activeAudioRouteTarget.value.name)
        VoiceCrashlyticsMonitor.setVoiceCustomKey(
            "ext_sr_active",
            WakeWordVoiceService.isExternalSpeechRecognizerActive.value.toString()
        )
    }

    /**
     * Serializes the contents of the fixed-size 5-entry [ArrayDeque] ([recentTransitionsRingBuffer])
     * and current [CoordinatorDebugHudState] into a human-readable string for clipboard export.
     * Uses thread-safe snapshotting under [logBufferLock] without mutating UI flows from background threads.
     */
    fun serializeRecentTransitionsForClipboard(): String {
        val windowFocusedNow = isWindowFocused && hasActiveWindowFocus()
        val currentLoopState = computeCurrentSpeechLoopUiState()
        val anchoredSilence = reanchorSilenceThresholdsForState(loopState = currentLoopState)
        val ringBufferEntries = synchronized(logBufferLock) {
            recentTransitionsRingBuffer.toList()
        }
        val hud = buildDebugHudSnapshot(
            currentLoopState = currentLoopState,
            windowFocusedNow = windowFocusedNow,
            anchoredSilence = anchoredSilence,
            transitionsSnapshot = ringBufferEntries
        )
        return buildString {
            appendLine("=== SpeechRecognition Debug HUD ===")
            appendLine("Loop State: ${hud.loopState.label} (${hud.loopState.name})")
            appendLine("Last Stage: ${hud.lastTransitionStage}")
            appendLine(
                "Anchored Silence: floor=${hud.anchoredPartialFloorMs}ms, possiblyComplete=${hud.anchoredPossiblyCompleteSilenceMs}ms, complete=${hud.anchoredCompleteSilenceMs}ms (${hud.anchoredSilenceStateLabel})"
            )
            appendLine("Rate-Limiter Bypass: ${hud.lastRateLimitBypassStatus} (bypassed=${hud.isRateLimiterBypassed}, reason=${hud.lastBypassReason ?: "none"})")
            appendLine("Flags: listening=${hud.isListening}, windowFocus=${hud.isWindowFocused}, extSrActive=${hud.isExternalSrActive}")
            appendLine("Counters: idleTimeouts=${hud.consecutiveIdleTimeouts}, transientErrors=${hud.consecutiveTransientErrors}, totalErrors=${hud.totalErrors}, recreations=${hud.recognizerRecreationCount}")
            appendLine("--- Last 5 Transition Logs (ArrayDeque) ---")
            if (ringBufferEntries.isEmpty()) {
                appendLine("(none)")
            } else {
                ringBufferEntries.forEachIndexed { idx, entry ->
                    appendLine("${idx + 1}. $entry")
                }
            }
        }.trimEnd().take(MAX_CLIPBOARD_CHARS)
    }

    fun clearTraceHistory() {
        synchronized(logBufferLock) {
            recentTransitionsRingBuffer.clear()
            logBuffer.clear()
        }
        clearCompanionSrTrace()
        WakeWordVoiceService.resetCustomWakeWordDedupCache()
        WakeWordVoiceService.resetIdempotentReleaseFlagsForTraceReset()
        _traceHistory.value = emptyList()
        lastTransitionStageInternal = "CLEARED"
        refreshMutexSnapshotFlow()
    }

    // Saved AudioManager.STREAM_SYSTEM state for temporary chime suppression
    private var isSystemStreamMutedByCoordinator: Boolean = false
    private var savedSystemStreamVolume: Int = -1
    private var wasSystemStreamAlreadyMuted: Boolean = false

    private val coordinatorWeakRef = java.lang.ref.WeakReference(this)

    init {
        serviceBridgeScope.launch(start = CoroutineStart.UNDISPATCHED) {
            WakeWordVoiceService.serviceSpeechEvents.collect { event ->
                if (isDestroyedInstance ||
                    !WakeWordVoiceService.isCoordinatorBridgeActive(coordinatorBridgeToken) ||
                    !isSessionTokenActiveForCallbacks(event.sessionId)
                ) {
                    return@collect
                }
                when (event) {
                    is ServiceSpeechEvent.ReadyForSpeech -> recognitionListener.onReadyForSpeech(event.params)
                    is ServiceSpeechEvent.BeginningOfSpeech -> recognitionListener.onBeginningOfSpeech()
                    is ServiceSpeechEvent.RmsChanged -> recognitionListener.onRmsChanged(event.rmsDb)
                    is ServiceSpeechEvent.BufferReceived -> recognitionListener.onBufferReceived(event.buffer)
                    is ServiceSpeechEvent.EndOfSpeech -> recognitionListener.onEndOfSpeech()
                    is ServiceSpeechEvent.PartialTranscripts -> {
                        val bundle = Bundle().apply {
                            putStringArrayList(
                                SpeechRecognizer.RESULTS_RECOGNITION,
                                ArrayList(event.candidates)
                            )
                        }
                        recognitionListener.onPartialResults(bundle)
                    }
                    is ServiceSpeechEvent.FinalResults -> {
                        val bundle = Bundle().apply {
                            putStringArrayList(
                                SpeechRecognizer.RESULTS_RECOGNITION,
                                ArrayList(event.candidates)
                            )
                        }
                        recognitionListener.onResults(bundle)
                    }
                    is ServiceSpeechEvent.Error -> {
                        if (event.isPausedAtError && isPausedOrHaltedForRestart()) {
                            restartJob?.cancel()
                            restartJob = null
                            pendingRestartReason = null
                            WakeWordVoiceService.cancelScheduledServiceSpeechRestarts("service_error_paused")
                        }
                        recognitionListener.onError(event.errorCode)
                    }
                    is ServiceSpeechEvent.Event -> recognitionListener.onEvent(event.eventType, event.params)
                }
            }
        }
        WakeWordVoiceService.onBeforeExternalSrAcquiredCallback = { reason ->
            coordinatorWeakRef.get()?.cancelPendingTimersBeforeExternalSrAcquire(reason)
        }
        WakeWordVoiceService.onResumePassiveCoordinatorListeningCallback = {
            coordinatorWeakRef.get()?.resumePassiveListeningAfterUiMic() == true
        }
        runCatching {
            val sticky = appContext.registerReceiver(
                criticalBatteryReceiver,
                android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            )
            isBatteryReceiverRegistered = true
            if (sticky != null) {
                val level = sticky.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
                val scale = sticky.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
                if (level >= 0 && scale > 0) {
                    val pct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
                    val status = sticky.getIntExtra(
                        android.os.BatteryManager.EXTRA_STATUS,
                        android.os.BatteryManager.BATTERY_STATUS_UNKNOWN
                    )
                    val plugged = sticky.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0)
                    val isCharging = plugged != 0 ||
                        status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
                        status == android.os.BatteryManager.BATTERY_STATUS_FULL
                    if (pct <= CRITICAL_BATTERY_PAUSE_THRESHOLD_PCT && !isCharging) {
                        _isCriticallyLowBatteryPaused.value = true
                    }
                }
            }
        }
        refreshMutexSnapshotFlow()
    }

    private fun isOnMainThread(): Boolean {
        val mainLooper = android.os.Looper.getMainLooper() ?: return true
        return android.os.Looper.myLooper() == mainLooper
    }

    internal fun recordTrace(stage: String, details: String, warnIfOffMain: Boolean = false) {
        val thread = Thread.currentThread()
        val onMain = isOnMainThread()
        val windowFocusedNow = isWindowFocused && hasActiveWindowFocus()
        val currentLoopState = computeCurrentSpeechLoopUiState()
        val mutexSnapshot =
            "state=${currentLoopState.name} listening=${_isListening.value} windowFocus=$windowFocusedNow transientLoss=$isTransientFocusLoss paused=$isIntentionallyPaused processing=$isProcessing asleep=$isAsleep dictating=$isInChatDictationMode bypass=$lastRateLimitBypassStatusInternal"
        val entry =
            "[SR-Trace] stage=$stage | thread=${thread.name}#${thread.id}(main=$onMain) | $mutexSnapshot | $details"
        if (warnIfOffMain && !onMain) {
            Log.w(TAG, "$entry [OFF-MAIN-THREAD]")
            Timber.tag(TAG).w("%s [OFF-MAIN-THREAD]", entry)
        } else {
            Log.d(TAG, entry)
            Timber.tag(TAG).d("%s", entry)
        }
        lastTransitionStageInternal = stage
        val compactHudLine = "${ currentLoopState.label } -> $stage | $details"
        val logEntry = TransitionLogEntry(
            timestampMs = System.currentTimeMillis(),
            stage = stage,
            formattedLine = entry,
            compactHudLine = compactHudLine
        )
        synchronized(logBufferLock) {
            while (recentTransitionsRingBuffer.size >= MAX_RECENT_TRANSITIONS) {
                recentTransitionsRingBuffer.removeFirst()
            }
            recentTransitionsRingBuffer.addLast(compactHudLine)
            while (logBuffer.size >= MAX_DIAGNOSTIC_REPORT_ENTRIES) {
                logBuffer.removeFirst()
            }
            logBuffer.addLast(logEntry)
        }
        appendCompanionSrTrace(entry)
        _traceHistory.update { current ->
            (listOf(entry) + current).take(MAX_DIAGNOSTIC_REPORT_ENTRIES)
        }
        refreshMutexSnapshotFlow()
        if (stage != "CB_ON_PARTIAL_RESULTS" && stage != "CB_ON_RESULTS") {
            VoiceCrashlyticsMonitor.logVoiceBreadcrumb("SR:$stage", "$mutexSnapshot | $details")
        } else {
            VoiceCrashlyticsMonitor.logVoiceBreadcrumb("SR:$stage", mutexSnapshot)
        }
        onDiagnosticTrace(stage, "$mutexSnapshot | $details")
    }

    /**
     * Updates the active window focus state from `MainActivity.onWindowFocusChanged`.
     * - When focus is lost (`focused == false`): immediately sets `isTransientFocusLoss = true` and
     *   cancels `windowFocusDebounceJob` and `restartJob`. Does NOT recreate or restart [SpeechRecognizer].
     * - When focus is gained (`focused == true`): immediately resets `isTransientFocusLoss = false`
     *   before scheduling the [WINDOW_FOCUS_DEBOUNCE_MS] (`1500ms`) re-arm job so stale focus-loss
     *   flags never abort subsequent restart attempts.
     */
    fun setWindowFocused(focused: Boolean) {
        isWindowFocused = focused
        windowFocusDebounceJob?.cancel()
        windowFocusDebounceJob = null
        if (!focused) {
            isTransientFocusLoss = true
            if (pendingRestartReason != REASON_SCO_DISCONNECT_DEFAULT_ROUTE_FALLBACK) {
                restartJob?.cancel()
                restartJob = null
                pendingRestartReason = null
            }
            restoreSystemStreamAfterStartChime()
            recordTrace(
                "SET_WINDOW_FOCUSED",
                "focused=false isTransientFocusLoss=true -> cancelled windowFocusDebounceJob & restartJob"
            )
        } else {
            isTransientFocusLoss = false
            recordTrace(
                "SET_WINDOW_FOCUSED",
                "focused=true isTransientFocusLoss=$isTransientFocusLoss debounceMs=$WINDOW_FOCUS_DEBOUNCE_MS"
            )
            windowFocusDebounceJob = scope.launch(mainDispatcher) {
                delay(WINDOW_FOCUS_DEBOUNCE_MS)
                if (!isWindowFocused) return@launch
                isTransientFocusLoss = false
                isWaitingForFocusRecovery = false
                val shouldResumeDictation = (shouldKeepContinuousChatDictation() || isInChatDictationMode) && !isAsleep
                val isHandsFreeModeEnabled = (isContinuousModeEnabled() || isPassiveWakeListeningEnabled() || isPassiveWakeSessionActive) && !isAsleep
                val isProcessingCommandNow = isProcessing || isExternalGuardBlocked()
                if (shouldResumeDictation && !isProcessingCommandNow) {
                    isIntentionallyPaused = false
                    isInputFocusPaused = false
                    consecutiveIdleTimeouts = 0
                    consecutiveTransientErrors = 0
                    recordTrace(
                        "SET_WINDOW_FOCUSED_REARM",
                        "focused=true isTransientFocusLoss=false mode=DICTATING -> debounced ${WINDOW_FOCUS_DEBOUNCE_MS}ms re-arm"
                    )
                    if (!_isListening.value && !hasPendingRestart) {
                        setInChatDictationMode(true)
                        val startedDictation = startListening(
                            userInitiated = false,
                            bypassRateLimit = true,
                            reason = "window_focus_rearm_dictating"
                        )
                        if (startedDictation) {
                            armDictationSilencePromptTimer(resetStartTime = false)
                        }
                    } else {
                        refreshMutexSnapshotFlow()
                    }
                } else if (isHandsFreeModeEnabled && !isProcessingCommandNow) {
                    isIntentionallyPaused = false
                    isInputFocusPaused = false
                    consecutiveIdleTimeouts = 0
                    consecutiveTransientErrors = 0
                    recordTrace(
                        "SET_WINDOW_FOCUSED_REARM",
                        "focused=true isTransientFocusLoss=false mode=PASSIVE_LISTENING -> debounced ${WINDOW_FOCUS_DEBOUNCE_MS}ms re-arm"
                    )
                    if (autoStartOnWindowFocus && !_isListening.value && !hasPendingRestart) {
                        startListening(userInitiated = false)
                    } else if (!autoStartOnWindowFocus) {
                        startPassivePcmSpotterMonitoring(reason = "window_focus_rearm_pcm_spotter")
                    } else {
                        refreshMutexSnapshotFlow()
                    }
                } else {
                    refreshMutexSnapshotFlow()
                }
            }
        }
    }

    /**
     * Switches passive wake-word monitoring from the heavy [SpeechRecognizer] to the lightweight,
     * custom PCM-based audio spotter ([onFallbackToPcmRequested]). Eliminates continuous system
     * start/stop chimes ("ding") and prevents OS background service kills from high binder/resource usage.
     */
    fun startPassivePcmSpotterMonitoring(reason: String = "passive_pcm_spotter"): Boolean {
        if (isAsleep || isIntentionallyPaused || isProcessing || isInChatDictationMode) {
            return false
        }
        restartJob?.cancel()
        restartJob = null
        transientFocusRecoveryJob?.cancel()
        transientFocusRecoveryJob = null
        isWaitingForFocusRecovery = false
        if (_isListening.value) {
            stopListening(markIntentionallyPaused = false)
        }
        isPassiveWakeSessionActive = true
        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
        recordTrace(
            "START_PASSIVE_PCM_SPOTTER_MONITORING",
            "reason=$reason extSrActive=false delegating passive monitoring to custom PCM audio spotter"
        )
        refreshMutexSnapshotFlow()
        onFallbackToPcmRequested()
        return true
    }

    /**
     * Schedules at most ONE bounded, debounced recovery retry after `CB_ON_ERROR_CLIENT_TRANSIENT_FOCUS_SKIP`
     * (or transient focus hard-kill while hands-free is active) so the coordinator never deadlocks in
     * `PROCESSING` with `listening=false` and `extSrActive=false`, and never spins an unbounded recreation loop.
     */
    private fun scheduleSingleBoundedTransientFocusRecovery(reason: String) {
        if (transientFocusRecoveryJob?.isActive == true) {
            recordTrace(
                "TRANSIENT_FOCUS_RECOVERY_ALREADY_QUEUED",
                "reason=$reason skipping duplicate recovery timer"
            )
            return
        }
        recordTrace(
            "TRANSIENT_FOCUS_RECOVERY_SCHEDULED",
            "reason=$reason delayMs=$TRANSIENT_FOCUS_RECOVERY_DELAY_MS loopState=${computeCurrentSpeechLoopUiState().name}"
        )
        transientFocusRecoveryJob = scope.launch(mainDispatcher) {
            try {
                delay(TRANSIENT_FOCUS_RECOVERY_DELAY_MS)
                val handsFreeStillActive = (
                    isContinuousModeEnabled() ||
                        isPassiveWakeListeningEnabled() ||
                        isPassiveWakeSessionActive
                    ) && !isAsleep && !isIntentionallyPaused
                if (!handsFreeStillActive) {
                    isWaitingForFocusRecovery = false
                    return@launch
                }
                val focusStabilized = isWindowFocused &&
                    hasActiveWindowFocus() &&
                    !isTransientFocusLoss &&
                    !isTransientAudioFocusLoss
                if (focusStabilized && !isExternalGuardBlocked()) {
                    isWaitingForFocusRecovery = false
                    cancelProcessingWatchdog(reason = "transient_focus_recovery_fire")
                    isProcessing = false
                    if (!autoStartOnWindowFocus && !isInChatDictationMode) {
                        startPassivePcmSpotterMonitoring(reason = "transient_focus_recovery_pcm_handoff")
                    } else if (!_isListening.value && !shouldAbortListening()) {
                        resetRecognizerInstanceInternal()
                        startListening(
                            userInitiated = false,
                            bypassRateLimit = false,
                            reason = "transient_focus_skip_single_recovery"
                        )
                    }
                } else if (!autoStartOnWindowFocus && !isInChatDictationMode && !isTransientAudioFocusLoss) {
                    // Hand off cleanly to passive PCM wake-word monitoring via finally-safe fallback
                    isWaitingForFocusRecovery = false
                    cancelProcessingWatchdog(reason = "transient_focus_recovery_passive_fallback")
                    isProcessing = false
                    startPassivePcmSpotterMonitoring(reason = "transient_focus_skip_passive_handoff")
                }
            } finally {
                transientFocusRecoveryJob = null
                if (!_isListening.value) {
                    cancelProcessingWatchdog(reason = "transient_focus_recovery_finally_guard")
                    isProcessing = false
                    if (!isInChatDictationMode) {
                        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                    }
                    refreshMutexSnapshotFlow()
                }
            }
        }
    }

    /**
     * Sets [isIntentionallyPaused]. When `true`, cancels any pending restart and stops active listening.
     */
    fun setIntentionallyPaused(paused: Boolean) {
        if (!paused) {
            manualStopLatched.set(false)
        }
        if (isInChatDictationMode && paused) {
            setInChatDictationMode(false, forceClearWakeLatch = true)
        }
        isIntentionallyPaused = paused
        recordTrace("SET_INTENTIONALLY_PAUSED", "paused=$paused")
        if (paused) {
            stopListening(markIntentionallyPaused = true)
        }
    }

    /**
     * Enters a transient command-processing state (`isProcessingCommand = true`) before a voice
     * command or external Intent is dispatched, without setting `isIntentionallyPaused = true`
     * or disabling the user's Hands-Free Radar state.
     */
    fun pauseForCommandDispatch(reason: String = "voice_navigation_command") {
        isProcessing = true
        isIntentionallyPaused = false
        armProcessingWatchdog()
        recordTrace(
            "PAUSE_FOR_COMMAND_DISPATCH",
            "reason=$reason (transient isProcessingCommand=true, isIntentionallyPaused=false)"
        )
        stopListening(markIntentionallyPaused = false)
    }

    /**
     * Completes command processing (`isProcessingCommand = false`) and re-arms continuous
     * hands-free listening without requiring a manual radar toggle.
     */
    fun completeCommandProcessingAndRearm(
        delayMs: Long = DEFAULT_RESTART_DEBOUNCE_MS,
        reason: String = "command_completed"
    ) {
        resumeAfterCommandNavigation(delayMs = delayMs, reason = reason)
    }

    /**
     * Clears the command-dispatch suspension guard after the in-app navigation transition
     * settles and schedules a debounced passive wake-word listening restart if continuous mode
     * is enabled and not in Sleep Mode.
     */
    fun resumeAfterCommandNavigation(
        delayMs: Long = DEFAULT_RESTART_DEBOUNCE_MS,
        reason: String = "navigation_settled"
    ) {
        cancelProcessingWatchdog()
        isProcessing = false
        if (isWindowFocused) {
            isTransientFocusLoss = false
        }
        if (!isAsleep) {
            isIntentionallyPaused = false
            isInputFocusPaused = false
            consecutiveIdleTimeouts = 0
            val canRestart = isContinuousModeEnabled() && !shouldAbortListening()
            recordTrace(
                "RESUME_AFTER_COMMAND_NAVIGATION",
                "reason=$reason delayMs=$delayMs continuous=${isContinuousModeEnabled()} canRestart=$canRestart"
            )
            if (canRestart) {
                scheduleDebouncedRestart(delayMs = delayMs)
            }
        } else {
            recordTrace(
                "RESUME_AFTER_COMMAND_SKIPPED",
                "reason=$reason skipped because isAsleep=true"
            )
        }
    }

    /**
     * Updates the Sleep Mode state. When `asleep == true`, stops active recognition and aborts restarts.
     */
    fun setSleeping(asleep: Boolean) {
        isAsleep = asleep
        recordTrace("SET_SLEEPING", "asleep=$asleep")
        if (asleep) {
            stopListening(markIntentionallyPaused = true)
        } else {
            isIntentionallyPaused = false
            isInputFocusPaused = false
            consecutiveIdleTimeouts = 0
        }
    }

    /**
     * Updates the processing guard state (e.g., AI generation or TTS playback in progress).
     * When `processing == true`, arms a strict 15-second watchdog timer ([PROCESSING_WATCHDOG_TIMEOUT_MS])
     * that forces recovery back to `PASSIVE_LISTENING` or `PAUSED_OR_IDLE` and resets `extSrActive = false`
     * if the network fails or stalls.
     */
    fun setProcessingState(processing: Boolean, lockForActiveTurn: Boolean = false) {
        synchronized(stateLock) {
            val nextPipelineState = when {
                processing -> SpeechPipelineState.PROCESSING_DISPATCH
                else -> SpeechPipelineState.IDLE
            }
            _speechPipelineState.value = nextPipelineState

            if (processing && isProcessing) {
                if (lockForActiveTurn && !isTurnProcessingLocked) {
                    isTurnProcessingLocked = true
                }
                refreshMutexSnapshotFlow()
                return
            }
            if (!processing && !isProcessing) {
                isTurnProcessingLocked = false
                cancelProcessingWatchdog(reason = "already_idle")
                refreshMutexSnapshotFlow()
                return
            }
            val previousState = computeCurrentSpeechLoopUiState()
            isProcessing = processing
            if (processing) {
                isTurnProcessingLocked = lockForActiveTurn
                restartJob?.cancel()
                restartJob = null
                clearWakeHandoffLatch(reason = "processing_started")
                clearDictationSilencePromptInternal()
                armProcessingWatchdog()
            } else {
                isTurnProcessingLocked = false
                cancelProcessingWatchdog()
            }
            val nextState = computeCurrentSpeechLoopUiState()
            Timber.tag(TAG).d(
                "StateTransition [setProcessingState]: %s -> %s (processing=%b, pipeline=%s)",
                previousState.label,
                nextState.label,
                processing,
                nextPipelineState.name
            )
            recordTrace("SET_PROCESSING_STATE", "processing=$processing prev=${previousState.name} next=${nextState.name} pipeline=${nextPipelineState.name}")
            refreshMutexSnapshotFlow()
        }
    }

    private fun armProcessingWatchdog() {
        processingWatchdogJob?.cancel()
        processingWatchdogJob = scope.launch(mainDispatcher) {
            delay(PROCESSING_WATCHDOG_TIMEOUT_MS)
            if (isProcessing) {
                val prevState = computeCurrentSpeechLoopUiState()
                isProcessing = false
                isTurnProcessingLocked = false
                clearWakeHandoffLatch(reason = "processing_watchdog_timeout")
                if (isInChatDictationMode) {
                    setInChatDictationMode(false, forceClearWakeLatch = true)
                }
                val passiveOrContinuousActive = isContinuousModeEnabled() ||
                    isPassiveWakeListeningEnabled() ||
                    isPassiveWakeSessionActive ||
                    isHandsFreeMode
                val canResumePassive = passiveOrContinuousActive &&
                    !isAsleep &&
                    !isIntentionallyPaused &&
                    isWindowFocused &&
                    hasActiveWindowFocus()
                if (canResumePassive) {
                    isInputFocusPaused = false
                    isIntentionallyPaused = false
                    if (!isExternalGuardBlocked() && !isTtsOrStreamingPlaying()) {
                        handsFreeSuspendedForStopSendOrTts.set(false)
                        WakeWordVoiceService.setHandsFreeSuspendedForStopSendOrTts(false, "processing_watchdog_timeout_recovery")
                    }
                } else {
                    WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                }
                val nextState = computeCurrentSpeechLoopUiState()
                Timber.tag(TAG).w(
                    "Processing watchdog timeout (%dms) expired! Forcing transition %s -> %s (canResumePassive=%b extSrActive=%b)",
                    PROCESSING_WATCHDOG_TIMEOUT_MS,
                    prevState.label,
                    nextState.label,
                    canResumePassive,
                    WakeWordVoiceService.isExternalSpeechRecognizerActive.value
                )
                recordTrace(
                    "PROCESSING_WATCHDOG_TIMEOUT_RECOVERY",
                    "timeoutMs=$PROCESSING_WATCHDOG_TIMEOUT_MS prev=${prevState.name} next=${nextState.name} isProcessing=false extSrActive=${WakeWordVoiceService.isExternalSpeechRecognizerActive.value}"
                )
                VoiceCrashlyticsMonitor.recordVoiceAnomaly(
                    component = "SpeechRecognitionCoordinator",
                    operation = "processingWatchdogTimeout",
                    reason = "Voice processing watchdog expired after ${PROCESSING_WATCHDOG_TIMEOUT_MS}ms (${prevState.name} -> ${nextState.name})",
                    metadata = mapOf(
                        "prev_state" to prevState.name,
                        "next_state" to nextState.name,
                        "can_resume_passive" to canResumePassive.toString()
                    )
                )
                refreshMutexSnapshotFlow()
                if (canResumePassive && !shouldAbortListening()) {
                    scheduleRestart(
                        delayMs = SILENCE_TIMEOUT_ROLLOVER_DELAY_MS,
                        reason = "processing_watchdog_timeout_recovery"
                    )
                }
            }
        }
    }

    /**
     * Cancels the 15-second pre-stream processing watchdog once the first chunk arrives from Gemini.
     * The 15-second watchdog only protects against hung pre-stream network connections before data starts
     * arriving, never while text or audio is actively streaming to the screen.
     */
    fun cancelProcessingWatchdog(reason: String = "streaming_started") {
        val wasActive = processingWatchdogJob?.isActive == true
        processingWatchdogJob?.cancel()
        processingWatchdogJob = null
        if (wasActive) {
            Timber.tag(TAG).d("Cancelled processingWatchdogJob (reason=%s)", reason)
        }
    }

    /**
     * Handles Bluetooth SCO / BLE headset or wired headset connection/disconnection (`ACTION_AUDIO_BECOMING_NOISY`
     * or `ACTION_SCO_AUDIO_STATE_UPDATED` or `AudioDeviceCallback`).
     * Ensures connecting or disconnecting a Bluetooth headset mid-listening never crashes the `AudioRecord`
     * buffer or leaves `extSrActive` stuck `true`, and gracefully redirects audio capture to the active mic.
     */
    fun handleAudioRouteChanged(reason: String = "bluetooth_or_headset_route_changed") {
        val wasListening = _isListening.value
        val wasDictating = isInChatDictationMode
        val passiveOrContinuousActive = isContinuousModeEnabled() ||
            isPassiveWakeListeningEnabled() ||
            isPassiveWakeSessionActive ||
            isHandsFreeMode
        val isScoDisconnected = reason.contains("ACTION_SCO_AUDIO_STATE_UPDATED(state=0)", ignoreCase = true) ||
            (reason.contains("SCO_AUDIO_STATE", ignoreCase = true) && reason.contains("state=0", ignoreCase = true))
        if (!isScoDisconnected && AudioRouteMonitor.shouldIgnoreBluetoothRouteSwap(reason = reason, preferBuiltInMic = preferBuiltInMicProvider())) {
            AudioRouteMonitor.lockAudioManagerToBuiltInMicIfPreferred(appContext, preferBuiltInMic = true)
            recordTrace(
                "AUDIO_ROUTE_IGNORED_BUILTIN_LOCKED",
                "reason=$reason preferBuiltInMic=true listening=$wasListening dictating=$wasDictating"
            )
            return
        }
        val externalOtherSrHoldingMic = WakeWordVoiceService.isExternalSpeechRecognizerActive.value &&
            (WakeWordVoiceService.isUiDictationHandoffActive || (!wasListening && !wasDictating))

        recordTrace(
            "AUDIO_ROUTE_HANDOFF",
            "reason=$reason isScoDisconnected=$isScoDisconnected wasListening=$wasListening wasDictating=$wasDictating passiveOrContinuous=$passiveOrContinuousActive"
        )

        if (isScoDisconnected) {
            // Confirmed Decision 2: Always clear Bluetooth SCO & force built-in mic routing on every SCO disconnect
            runCatching {
                audioManager?.isBluetoothScoOn = false
                audioManager?.stopBluetoothSco()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    val commDevice = audioManager?.communicationDevice
                    if (commDevice != null && (
                            commDevice.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                                commDevice.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                            )
                    ) {
                        audioManager?.clearCommunicationDevice()
                    }
                }
            }
            AudioRouteMonitor.lockAudioManagerToBuiltInMicIfPreferred(appContext, preferBuiltInMic = true)

            // Safeguard 1: Immediately abort any pending 15s processingWatchdog and clear orphaned processing/guard state
            val hadWatchdogOrProcessing = hasPendingProcessingWatchdog || isProcessing || isTurnProcessingLocked
            cancelProcessingWatchdog(reason = "sco_disconnect_rebind")
            if (!isExternalGuardBlocked() && !isTtsOrStreamingPlaying()) {
                isProcessing = false
                isTurnProcessingLocked = false
                if (_speechPipelineState.value == SpeechPipelineState.PROCESSING_DISPATCH) {
                    _speechPipelineState.value = SpeechPipelineState.IDLE
                }
                if (!manualStopLatched.get()) {
                    handsFreeSuspendedForStopSendOrTts.set(false)
                    WakeWordVoiceService.setHandsFreeSuspendedForStopSendOrTts(false, "sco_disconnect_rebind")
                }
                if (!isAsleep && !isIntentionallyPaused) {
                    isTransientFocusLoss = false
                    isTransientAudioFocusLoss = false
                    isInputFocusPaused = false
                    isWaitingForFocusRecovery = false
                }
            }
            if (hadWatchdogOrProcessing) {
                recordTrace(
                    "SCO_DISCONNECT_WATCHDOG_ABORTED",
                    "reason=$reason isProcessingAfter=$isProcessing turnLockedAfter=$isTurnProcessingLocked"
                )
            }
        }

        if (!wasListening && !wasDictating && !passiveOrContinuousActive) {
            if (!isProcessing && !externalOtherSrHoldingMic) {
                WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
            }
            refreshMutexSnapshotFlow()
            return
        }

        if (isScoDisconnected) {
            val isBurstDuplicate = scoDisconnectDebounceJob?.isActive == true
            if (isBurstDuplicate) {
                scoDisconnectDebounceCount++
                scoDisconnectDebounceJob?.cancel()
                recordTrace(
                    "SCO_DISCONNECT_DEBOUNCED",
                    "reason=$reason burstCount=$scoDisconnectDebounceCount debounceMs=$SCO_DISCONNECT_DEBOUNCE_MS -> coalescing route bounce"
                )
            } else {
                val hadActiveRecognizerOrListening = wasListening || WakeWordVoiceService.hasActiveServiceSpeechRecognizer
                _isListening.value = false
                _liveRmsDb.value = 0f
                if (!wasDictating && !externalOtherSrHoldingMic) {
                    WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
                }
                if (hadActiveRecognizerOrListening) {
                    resetRecognizerInstanceInternal()
                }
                restartJob?.cancel()
                restartJob = null
                pendingRestartReason = null
                recordTrace(
                    "SCO_DISCONNECT_DEBOUNCE_QUEUED",
                    "reason=$reason debounceMs=$SCO_DISCONNECT_DEBOUNCE_MS fallbackDelayMs=$SCO_DISCONNECT_POST_DEBOUNCE_FALLBACK_DELAY_MS"
                )
            }
            refreshMutexSnapshotFlow()

            // Safeguard 2: 200ms coalescing debounce window before forcing built-in mic re-bind
            scoDisconnectDebounceJob = scope.launch(mainDispatcher) {
                delay(SCO_DISCONNECT_DEBOUNCE_MS)
                scoDisconnectDebounceJob = null

                AudioRouteMonitor.lockAudioManagerToBuiltInMicIfPreferred(appContext, preferBuiltInMic = true)
                cancelProcessingWatchdog(reason = "sco_disconnect_rebind_settled")
                if (!isExternalGuardBlocked() && !isTtsOrStreamingPlaying()) {
                    isProcessing = false
                    isTurnProcessingLocked = false
                    if (_speechPipelineState.value == SpeechPipelineState.PROCESSING_DISPATCH) {
                        _speechPipelineState.value = SpeechPipelineState.IDLE
                    }
                    if (!manualStopLatched.get()) {
                        handsFreeSuspendedForStopSendOrTts.set(false)
                        WakeWordVoiceService.setHandsFreeSuspendedForStopSendOrTts(false, "sco_disconnect_rebind_settled")
                    }
                }
                if (!isAsleep && !isIntentionallyPaused) {
                    isTransientFocusLoss = false
                    isTransientAudioFocusLoss = false
                    isInputFocusPaused = false
                    isWaitingForFocusRecovery = false
                }

                val stillDictating = wasDictating || isInChatDictationMode
                val stillPassive = isContinuousModeEnabled() ||
                    isPassiveWakeListeningEnabled() ||
                    isPassiveWakeSessionActive ||
                    isHandsFreeMode
                if (stillDictating && !isAsleep && !isIntentionallyPaused && !isProcessing && !isExternalGuardBlocked()) {
                    setInChatDictationMode(true)
                    WakeWordVoiceService.setExternalSpeechRecognizerActive(true, cancelPendingCoordinatorTimers = false)
                    scheduleRestart(
                        delayMs = BLUETOOTH_ROUTE_SETTLE_DELAY_MS,
                        reason = REASON_SCO_DISCONNECT_DEFAULT_ROUTE_FALLBACK
                    )
                } else if (stillPassive && !isAsleep && !isIntentionallyPaused && !isProcessing && !isExternalGuardBlocked()) {
                    val extSrBlocking = WakeWordVoiceService.isExternalSpeechRecognizerActive.value &&
                        (WakeWordVoiceService.isUiDictationHandoffActive || isInChatDictationMode)
                    if (!extSrBlocking) {
                        WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
                        lastStartAttemptEpochMs = 0L
                        if (autoStartOnWindowFocus) {
                            recordTrace(
                                "SCO_DISCONNECT_DEFAULT_ROUTE_FALLBACK_QUEUED",
                                "reason=$reason delayMs=$SCO_DISCONNECT_POST_DEBOUNCE_FALLBACK_DELAY_MS debounceMs=$SCO_DISCONNECT_DEBOUNCE_MS continuous=${isContinuousModeEnabled()}"
                            )
                            scheduleRestart(
                                delayMs = SCO_DISCONNECT_POST_DEBOUNCE_FALLBACK_DELAY_MS,
                                reason = REASON_SCO_DISCONNECT_DEFAULT_ROUTE_FALLBACK
                            )
                        } else {
                            startPassivePcmSpotterMonitoring(reason = REASON_SCO_DISCONNECT_DEFAULT_ROUTE_FALLBACK)
                        }
                    }
                }
                refreshMutexSnapshotFlow()
            }
            return
        }

        val hadActiveRecognizerOrListening = wasListening || WakeWordVoiceService.hasActiveServiceSpeechRecognizer
        _isListening.value = false
        _liveRmsDb.value = 0f
        if (!wasDictating && !externalOtherSrHoldingMic) {
            WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
        }
        if (hadActiveRecognizerOrListening) {
            resetRecognizerInstanceInternal()
        }

        val canRestartOnNewRoute = (wasDictating || passiveOrContinuousActive) &&
            !isAsleep &&
            !isIntentionallyPaused &&
            !isProcessing &&
            !externalOtherSrHoldingMic &&
            isWindowFocused &&
            hasActiveWindowFocus()

        if (canRestartOnNewRoute) {
            if (wasDictating) {
                setInChatDictationMode(true)
            }
            WakeWordVoiceService.setExternalSpeechRecognizerActive(true, cancelPendingCoordinatorTimers = false)
            scheduleRestart(
                delayMs = BLUETOOTH_ROUTE_SETTLE_DELAY_MS,
                reason = "bluetooth_route_handoff:$reason"
            )
        } else {
            if (wasDictating) {
                setInChatDictationMode(false)
            }
            if (!externalOtherSrHoldingMic) {
                WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
            }
            refreshMutexSnapshotFlow()
        }
    }

    /**
     * Enables or disables explicit in-chat dictation mode for the active chat composer.
     * Always executes in-process via [SpeechRecognizer] so the app never leaves the foreground.
     */
    fun setInChatDictationMode(enabled: Boolean, forceClearWakeLatch: Boolean = false) {
        if (!enabled &&
            isWakeHandoffLatched &&
            !forceClearWakeLatch &&
            !isAsleep &&
            !isProcessing &&
            !isIntentionallyPaused
        ) {
            recordTrace(
                "SET_DICTATION_FALSE_BLOCKED_BY_WAKE_LATCH",
                "preserving isInChatDictationMode=true while 180ms wake handoff is latched"
            )
            refreshMutexSnapshotFlow()
            return
        }
        if (!enabled) {
            isWakeHandoffLatched = false
        }
        val wasDictatingBefore = isInChatDictationMode
        val previousState = computeCurrentSpeechLoopUiState()
        isInChatDictationMode = enabled
        _isDictating.value = enabled
        if (enabled) {
            if (!wasDictatingBefore) {
                clearAccumulatedDictationState()
            }
            lastPartialFinalizedText = ""
            lastPartialFinalizedAtMs = 0L
            manualStopLatched.set(false)
            if (!wasDictatingBefore) {
                boundListenerSessionId = nextGlobalSessionId()
            } else if (boundListenerSessionId < 0L) {
                boundListenerSessionId = activeSessionId.get()
            }
            isIntentionallyPaused = false
            isInputFocusPaused = false
            consecutiveIdleTimeouts = 0
            consecutiveTransientErrors = 0
            WakeWordVoiceService.setExternalSpeechRecognizerActive(true, cancelPendingCoordinatorTimers = false)
        } else {
            cancelPostWakeIdleTimeout()
            cancelMidSpeechStallWatchdog()
            if (isManualHoldActive || _isManualHoldActiveFlow.value) {
                isManualHoldActive = false
                _isManualHoldActiveFlow.value = false
            }
            clearAccumulatedDictationState()
        }
        val nextState = computeCurrentSpeechLoopUiState()
        Timber.tag(TAG).d(
            "StateTransition [setInChatDictationMode]: %s -> %s (dictating=%b)",
            previousState.label,
            nextState.label,
            enabled
        )
        refreshMutexSnapshotFlow()
        if (wasDictatingBefore && !enabled) {
            if (_activeAudioRouteTarget.value != AudioRouteTarget.MAIN_CHAT) {
                _activeAudioRouteTarget.value = AudioRouteTarget.MAIN_CHAT
                routedPartialCallback = null
                routedFinalCallback = null
            }
            resetWaveformHistory()
            runCatching { onDictationModeExited() }
        }
    }

    /**
     * Starts additive routed dictation for [AudioRouteTarget.NEXUS_FILE_EDITOR] or
     * [AudioRouteTarget.NEXUS_VAULT_NOTE] using this single [SpeechRecognitionCoordinator] instance.
     */
    fun startRoutedDictation(
        target: AudioRouteTarget,
        onPartial: ((String) -> Unit)? = null,
        onFinal: (String) -> Unit
    ): Boolean {
        _activeAudioRouteTarget.value = target
        routedPartialCallback = if (onPartial != null) {
            { _, text -> onPartial(text) }
        } else {
            null
        }
        routedFinalCallback = { _, text -> onFinal(text) }
        onPrepareHardwareBeforeStart()
        val started = startDictation(userInitiated = true)
        if (!started && !SpeechRecognizer.isRecognitionAvailable(appContext)) {
            recordTrace("NEXUS_ROUTED_DICTATION_UNAVAILABLE", "target=${target.name}")
        }
        return started
    }

    /**
     * Stops active routed dictation and finalizes any buffered speech to its target before restoring `MAIN_CHAT`.
     */
    fun stopRoutedDictation() {
        if (isInChatDictationMode) {
            toggleInChatDictation()
        } else {
            setAudioRouteTarget(AudioRouteTarget.MAIN_CHAT)
            resetWaveformHistory()
        }
    }

    /**
     * Simulates or dispatches a transcript through the currently active [AudioRouteTarget].
     */
    fun dispatchRoutedTranscriptForTarget(transcript: String, isFinal: Boolean = true): Boolean {
        val clean = transcript.trim()
        if (clean.isEmpty()) return false
        val target = _activeAudioRouteTarget.value
        return if (target != AudioRouteTarget.MAIN_CHAT) {
            if (isFinal) {
                routedFinalCallback?.invoke(target, clean)
                setInChatDictationMode(false)
            } else {
                routedPartialCallback?.invoke(target, clean)
            }
            true
        } else {
            if (isFinal) {
                onFinalTranscripts(listOf(clean))
            } else {
                onPartialTranscripts(listOf(clean))
                true
            }
        }
    }

    /**
     * Immediately enters `DICTATING` for in-chat dictation, cancelling any scheduled
     * wake-to-dictation handoff timer (`wakeHandoffSettleJob` / `isWakeHandoffLatched`)
     * and any pending `SCHEDULE_RESTART_QUEUED` timer before acquiring the recognizer.
     */
    fun startInChatDictation(userInitiated: Boolean = true): Boolean {
        isDestroyedInstance = false
        val hadPendingWakeHandoff = hasPendingWakeHandoffSettle
        cancelPendingTimersBeforeExternalSrAcquire(reason = "start_in_chat_dictation")
        clearWakeHandoffLatch(reason = "start_in_chat_dictation")
        if (hadPendingWakeHandoff) {
            recordTrace(
                "WAKE_TO_DICTATION_HANDOFF_CANCELLED",
                "reason=start_in_chat_dictation userInitiated=$userInitiated"
            )
        }
        return startDictation(userInitiated = userInitiated, immediateInChatDictation = true)
    }

    /**
     * Starts live in-chat voice dictation via [SpeechRecognizer].
     * Transitions from `PASSIVE_LISTENING` to `DICTATING` without calling [destroy] or rebuilding
     * the [SpeechRecognizer] instance unless a non-recoverable error explicitly demands it.
     */
    @JvmOverloads
    fun startDictation(
        userInitiated: Boolean = true,
        immediateInChatDictation: Boolean = false
    ): Boolean {
        isDestroyedInstance = false
        manualStopLatched.set(false)
        handsFreeSuspendedForStopSendOrTts.set(false)
        WakeWordVoiceService.setHandsFreeSuspendedForStopSendOrTts(false, "start_dictation")
        if (userInitiated || immediateInChatDictation) {
            cancelPendingTimersBeforeExternalSrAcquire(
                reason = if (immediateInChatDictation) "start_in_chat_dictation" else "user_initiated_dictation"
            )
            clearWakeHandoffLatch(
                reason = if (immediateInChatDictation) "start_in_chat_dictation" else "user_initiated_dictation"
            )
            isAsleep = false
            lastStartAttemptEpochMs = 0L
            consecutiveIdleTimeouts = 0
            consecutiveTransientErrors = 0
            consecutiveDictationContinuationBypasses = 0
        }
        WakeWordVoiceService.setManualMicPriorityOverrideActive(userInitiated || isManualHoldActive)
        WakeWordVoiceService.clearInputFocusPaused()
        WakeWordVoiceService.setIntentionallyPaused(false)
        WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
        WakeWordVoiceService.setExternalSpeechRecognizerActive(true, cancelPendingCoordinatorTimers = false)
        AudioStateMediator.updateMicOwner(VoiceMicOwner.DICTATING)
        isWaitingForFocusRecovery = false
        transientFocusRecoveryJob?.cancel()
        transientFocusRecoveryJob = null
        restartJob?.cancel()
        restartJob = null
        pendingRestartReason = null
        isWindowFocused = true
        isTransientFocusLoss = false
        isTransientAudioFocusLoss = false
        cancelProcessingWatchdog()
        isProcessing = false
        isTurnProcessingLocked = false
        isIntentionallyPaused = false
        isInputFocusPaused = false
        clearAccumulatedDictationState()
        setInChatDictationMode(true)

        val configuredVoiceDelayMs = com.example.util.AppSettingsManager
            .getVoiceResponseDelayMs(appContext)
            .coerceIn(
                com.example.util.AppSettingsManager.MIN_VOICE_RESPONSE_DELAY_MS,
                com.example.util.AppSettingsManager.MAX_VOICE_RESPONSE_DELAY_MS
            )
        val nowAtDictationRequest = clockMs()
        if (!userInitiated && !immediateInChatDictation) {
            lastWakeHandoffDictationStartAtMs = nowAtDictationRequest
        }
        val withinPostResultsUnwindWindow = lastOnResultsCompletedAtMs > 0L &&
            (nowAtDictationRequest - lastOnResultsCompletedAtMs) in 0L until configuredVoiceDelayMs
        val shouldDeferWakeToDictationSettle = !userInitiated && !immediateInChatDictation && (
            configuredVoiceDelayMs > 0L ||
                isDispatchingOnResults ||
                withinPostResultsUnwindWindow ||
                WakeWordVoiceService.hasActiveServiceSpeechRecognizer
            )

        if (shouldDeferWakeToDictationSettle) {
            dictationInPlaceTransitionAtMs = 0L
            _isListening.value = false
            isWakeHandoffLatched = true
            val handoffAnchored = reanchorSilenceThresholdsForState(
                loopState = SpeechLoopUiState.DICTATING,
                isWakeHandoff = true
            )
            if (wakeHandoffSettleJob?.isActive == true) {
                refreshMutexSnapshotFlow()
                return true
            }
            recordTrace(
                "WAKE_TO_DICTATION_HANDOFF_DEFERRED",
                "settleDelayMs=$configuredVoiceDelayMs isDispatchingOnResults=$isDispatchingOnResults hadRecognizer=${WakeWordVoiceService.hasActiveServiceSpeechRecognizer} anchoredSilence=${handoffAnchored.partialFloorMs}/${handoffAnchored.possiblyCompleteMs}/${handoffAnchored.completeMs}ms"
            )
            refreshMutexSnapshotFlow()
            wakeHandoffSettleJob = scope.launch(mainDispatcher) {
                val handoffWaitStartMs = clockMs()
                // Guaranteed to run AFTER onResults() logs CB_ON_RESULTS_POST_DISPATCH and unwinds its stack frame.
                if (WakeWordVoiceService.hasActiveServiceSpeechRecognizer) {
                    resetRecognizerInstanceInternal()
                }
                if (configuredVoiceDelayMs > 0L) {
                    delay(configuredVoiceDelayMs)
                }
                wakeHandoffSettleJob = null
                isWakeHandoffLatched = false
                if (isInChatDictationMode &&
                    !isAsleep &&
                    !isIntentionallyPaused &&
                    !isTransientFocusLoss &&
                    !isTransientAudioFocusLoss &&
                    !shouldAbortListening() &&
                    !_isListening.value
                ) {
                    lastStartAttemptEpochMs = 0L
                    val firingAnchored = reanchorSilenceThresholdsForState(
                        loopState = SpeechLoopUiState.DICTATING,
                        isWakeHandoff = true
                    )
                    recordTrace(
                        "WAKE_TO_DICTATION_HANDOFF_FIRING",
                        "afterSettleDelayMs=$configuredVoiceDelayMs anchoredSilence=${firingAnchored.partialFloorMs}/${firingAnchored.possiblyCompleteMs}/${firingAnchored.completeMs}ms"
                    )
                    val startedAfterSettle = startListening(
                        userInitiated = false,
                        bypassRateLimit = true,
                        reason = "wake_to_dictation_settled_handoff"
                    )
                    if (startedAfterSettle) {
                        com.example.util.LatencyTelemetryTracker.recordWakeToAudioStreamStarted(
                            context = appContext,
                            configuredDelayMs = configuredVoiceDelayMs,
                            explicitActualMs = (clockMs() - handoffWaitStartMs).coerceAtLeast(0L)
                        )
                        armDictationSilencePromptTimer(resetStartTime = true)
                        armPostWakeIdleTimeout(resetStartTime = true)
                    } else if (SpeechRecognizer.isRecognitionAvailable(appContext) && !hasPendingRestart) {
                        setInChatDictationMode(false, forceClearWakeLatch = true)
                    }
                } else {
                    recordTrace(
                        "WAKE_TO_DICTATION_HANDOFF_CANCELLED_AT_FIRE",
                        "dictating=$isInChatDictationMode asleep=$isAsleep paused=$isIntentionallyPaused isListening=${_isListening.value}"
                    )
                    if (isProcessing && !isExternalGuardBlocked()) {
                        setProcessingState(false)
                    }
                    if (!isInChatDictationMode || isAsleep || isIntentionallyPaused) {
                        setInChatDictationMode(false, forceClearWakeLatch = true)
                    }
                    val passiveOrContinuousActive = isContinuousModeEnabled() ||
                        isPassiveWakeListeningEnabled() ||
                        isPassiveWakeSessionActive
                    if (passiveOrContinuousActive &&
                        !isAsleep &&
                        !isIntentionallyPaused &&
                        !isProcessing &&
                        !isExternalGuardBlocked() &&
                        !_isListening.value &&
                        !hasPendingRestart
                    ) {
                        isInputFocusPaused = false
                        scheduleRestart(
                            delayMs = SILENCE_TIMEOUT_ROLLOVER_DELAY_MS,
                            reason = "wake_handoff_cancelled_rearm"
                        )
                    } else if (!passiveOrContinuousActive && !isInChatDictationMode && !isProcessing) {
                        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                        refreshMutexSnapshotFlow()
                    }
                }
            }
            return true
        }

        clearWakeHandoffLatch(reason = "entering_dictating_immediately")
        if (_isListening.value && WakeWordVoiceService.hasActiveServiceSpeechRecognizer) {
            // Manual Mic Priority Override: cleanly cancel any passive/stale recognizer cycle so we
            // deterministically bind a fresh dictation RecognizerIntent with listening = true.
            isRecognizerSessionActive = false
            _isListening.value = false
            WakeWordVoiceService.cancelCoordinatorSpeechSession(
                reason = "start_dictation_preempt",
                destroyInstance = false
            )
        }
        dictationInPlaceTransitionAtMs = 0L
        val started = startListening(
            userInitiated = userInitiated,
            bypassRateLimit = true,
            reason = if (userInitiated) "manual_mic_priority_override" else "in_chat_dictation"
        )
        if (started) {
            if (!userInitiated) {
                com.example.util.LatencyTelemetryTracker.recordWakeToAudioStreamStarted(
                    context = appContext,
                    configuredDelayMs = configuredVoiceDelayMs,
                    explicitActualMs = 0L
                )
            }
            armDictationSilencePromptTimer(resetStartTime = true)
            armOrResetMidSpeechStallWatchdog("start_dictation")
            if (!userInitiated) {
                armPostWakeIdleTimeout(resetStartTime = true)
            }
        } else if (SpeechRecognizer.isRecognitionAvailable(appContext)) {
            setInChatDictationMode(false, forceClearWakeLatch = true)
        }
        return started
    }

    /**
     * Toggles in-chat dictation on or off using the on-device [SpeechRecognizer] instance.
     * When toggled off manually by the user while dictation has accumulated or partial speech,
     * immediately finalizes and dispatches the combined message before stopping.
     * Returns `true` if in-chat dictation is now active.
     */
    fun toggleInChatDictation(): Boolean {
        return if (isInChatDictationMode) {
            clearWakeHandoffLatch(reason = "manual_toggle_off")
            val hasBufferedSpeech = synchronized(accumulatedDictationSegments) {
                accumulatedDictationSegments.isNotEmpty()
            } || lastPartialCandidates.isNotEmpty()
            if (hasBufferedSpeech) {
                finalizeAccumulatedDictation(reason = "manual_mic_tap_stop")
            } else {
                setInChatDictationMode(false, forceClearWakeLatch = true)
            }
            stopListening(markIntentionallyPaused = !isContinuousModeEnabled())
            if (isContinuousModeEnabled() && !shouldAbortListening()) {
                scheduleDebouncedRestart(delayMs = DEFAULT_RESTART_DEBOUNCE_MS)
            }
            false
        } else {
            startInChatDictation(userInitiated = true)
        }
    }

    /**
     * Returns `true` if any window focus, pause, sleep, processing, or permission guard currently
     * blocks starting the [SpeechRecognizer] or `AudioRecord.startRecording()`.
     * Note: `isInputFocusPaused` NEVER blocks dictation (`isInChatDictationMode` or `userInitiated`).
     */
    fun diagnoseAbortGuardReason(forUserInitiated: Boolean = userInitiated): String? {
        if (handsFreeSuspendedForStopSendOrTts.get()) return "handsFreeSuspendedForStopSendOrTts=true"
        if (WakeWordVoiceService.isHandsFreeSuspendedForStopSendOrTts) return "serviceHandsFreeSuspendedForStopSendOrTts=true"
        if (manualStopLatched.get() && !forUserInitiated) return "manualStopLatched=true"
        val continuousHandsFreeActive = (isContinuousModeEnabled() || isPassiveWakeListeningEnabled() || isPassiveWakeSessionActive) &&
            !isAsleep &&
            !isInChatDictationMode
        if (!continuousHandsFreeActive && !isInChatDictationMode && (!isWindowFocused || !hasActiveWindowFocus())) {
            return "noActiveWindowFocus(windowFocused=$isWindowFocused)"
        }
        if (!isInChatDictationMode && !forUserInitiated && isInputFocusPaused) return "isInputFocusPaused=true"
        if (isIntentionallyPaused) return "isIntentionallyPaused=true"
        if (isAsleep) return "isAsleep=true"
        if (!isInChatDictationMode && !forUserInitiated && _isCriticallyLowBatteryPaused.value) {
            return "isCriticallyLowBatteryPaused=true"
        }
        if (isProcessing) return "isProcessing=true"
        if (isExternalGuardBlocked()) return "isExternalGuardBlocked=true"
        if (!hasRecordAudioPermission()) return "missingRecordAudioPermission=true"
        return null
    }

    fun shouldAbortListening(): Boolean {
        val guardReason = diagnoseAbortGuardReason()
        if (guardReason != null) {
            if (isInChatDictationMode && !manualStopLatched.get() && !isIntentionallyPaused) {
                isInputFocusPaused = false
            }
            Log.d(TAG, "Aborting startListening: $guardReason")
            return true
        }
        if (isInChatDictationMode && !manualStopLatched.get() && !isIntentionallyPaused) {
            isInputFocusPaused = false
        }
        return false
    }

    /**
     * Builds the [RecognizerIntent] configured with free-form speech model and re-anchored silence windows:
     * - When [forDictation] is `true` (in-chat dictation / `WAKE_HANDOFF`): `max(5500L, configured)` possibly complete silence,
     *   `max(6500L, configured + 1000L)` complete silence, `2500L` partial finalize floor.
     * - When [forDictation] is `false` (passive wake word / `PAUSED_OR_IDLE`): `3000L` possibly complete silence, `5000L` complete silence.
     */
    fun createRecognizerIntent(forDictation: Boolean = isInChatDictationMode): Intent {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        val anchorLabel = if (forDictation) {
            if (isWakeHandoffLatched || wakeHandoffSettleJob?.isActive == true) "WAKE_HANDOFF" else SpeechLoopUiState.DICTATING.name
        } else {
            computeCurrentSpeechLoopUiState().name
        }
        val anchored = computeAnchoredSilenceThresholds(
            forDictation = forDictation,
            anchorStateLabel = anchorLabel
        )
        _anchoredSilenceThresholds.value = anchored
        WakeWordManager.configureRecognizerIntent(
            intent = intent,
            callingPackage = appContext.packageName,
            possiblyCompleteSilenceMs = anchored.possiblyCompleteMs,
            completeSilenceMs = anchored.completeMs
        )
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, anchored.possiblyCompleteMs)
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, anchored.completeMs)
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 3000L)
        return intent
    }

    /**
     * Temporarily mutes [AudioManager.STREAM_SYSTEM] prior to calling [SpeechRecognizer.startListening]
     * so the repetitive OS start chime ("ding") is silenced during continuous recognition.
     * Restored immediately in [RecognitionListener.onReadyForSpeech] or by [unmuteWatchdogJob].
     */
    internal fun muteSystemStreamForStartChime() {
        if (!muteSystemChimeOnStart) return
        val am = audioManager ?: return
        try {
            if (!isSystemStreamMutedByCoordinator) {
                savedSystemStreamVolume = am.getStreamVolume(AudioManager.STREAM_SYSTEM)
                wasSystemStreamAlreadyMuted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    am.isStreamMute(AudioManager.STREAM_SYSTEM)
                } else {
                    savedSystemStreamVolume == 0
                }
                if (!wasSystemStreamAlreadyMuted) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        am.adjustStreamVolume(
                            AudioManager.STREAM_SYSTEM,
                            AudioManager.ADJUST_MUTE,
                            0
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        am.setStreamMute(AudioManager.STREAM_SYSTEM, true)
                    }
                    isSystemStreamMutedByCoordinator = true
                }
            }
            unmuteWatchdogJob?.cancel()
            unmuteWatchdogJob = scope.launch(mainDispatcher) {
                delay(SYSTEM_STREAM_UNMUTE_WATCHDOG_MS)
                restoreSystemStreamAfterStartChime()
            }
        } catch (se: SecurityException) {
            Log.w(TAG, "Cannot mute STREAM_SYSTEM due to DND policy: ${se.message}")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to mute STREAM_SYSTEM: ${e.message}")
        }
    }

    /**
     * Restores [AudioManager.STREAM_SYSTEM] volume/mute state after [SpeechRecognizer] is ready
     * or if recognition stops/errors.
     */
    internal fun restoreSystemStreamAfterStartChime() {
        unmuteWatchdogJob?.cancel()
        unmuteWatchdogJob = null
        if (!isSystemStreamMutedByCoordinator) return
        val am = audioManager
        isSystemStreamMutedByCoordinator = false
        if (am == null) return
        try {
            if (!wasSystemStreamAlreadyMuted) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    am.adjustStreamVolume(
                        AudioManager.STREAM_SYSTEM,
                        AudioManager.ADJUST_UNMUTE,
                        0
                    )
                } else {
                    @Suppress("DEPRECATION")
                    am.setStreamMute(AudioManager.STREAM_SYSTEM, false)
                }
                if (savedSystemStreamVolume > 0) {
                    am.setStreamVolume(AudioManager.STREAM_SYSTEM, savedSystemStreamVolume, 0)
                }
            }
        } catch (se: SecurityException) {
            Log.w(TAG, "Cannot restore STREAM_SYSTEM due to DND policy: ${se.message}")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to restore STREAM_SYSTEM: ${e.message}")
        } finally {
            savedSystemStreamVolume = -1
            wasSystemStreamAlreadyMuted = false
        }
    }

    /**
     * Returns `true` if `AudioManager.STREAM_SYSTEM` is currently muted by this coordinator.
     */
    internal fun isSystemStreamCurrentlyMutedByCoordinator(): Boolean =
        isSystemStreamMutedByCoordinator

    /**
     * Starts listening with [SpeechRecognizer] if `MainActivity` has active window focus,
     * all state guards pass, and the minimum debounce window has elapsed (unless [userInitiated] is `true`
     * or [bypassRateLimit] / `reason == "silence_timeout_loop"` is active).
     */
    fun startListening(
        userInitiated: Boolean = false,
        bypassRateLimit: Boolean = false,
        reason: String? = null
    ): Boolean {
        isDestroyedInstance = false
        val entryState = computeCurrentSpeechLoopUiState()
        this.userInitiated = userInitiated
        restartJob?.cancel()
        restartJob = null
        pendingRestartReason = null

        val isSilenceRollover = bypassRateLimit || isManualHoldActive || reason == REASON_SILENCE_TIMEOUT_LOOP
        if (isSilenceRollover) {
            lastStartAttemptEpochMs = 0L
            isRateLimiterBypassedInternal = true
            val resolvedReason = when {
                isManualHoldActive -> reason ?: "manual_hold_override"
                else -> reason ?: REASON_SILENCE_TIMEOUT_LOOP
            }
            lastBypassReasonInternal = resolvedReason
            lastRateLimitBypassStatusInternal = "BYPASSED ($resolvedReason)"
        } else if (userInitiated) {
            isRateLimiterBypassedInternal = true
            lastBypassReasonInternal = "userInitiated"
            lastRateLimitBypassStatusInternal = "BYPASSED (userInitiated)"
        } else {
            isRateLimiterBypassedInternal = false
            lastBypassReasonInternal = reason
            lastRateLimitBypassStatusInternal = "NORMAL"
        }

        Timber.tag(TAG).d(
            "startListening() entry | state=%s userInitiated=%b bypassRateLimit=%b reason=%s rateLimiterStatus=%s lastStartEpochMs=%d",
            entryState.label,
            userInitiated,
            bypassRateLimit,
            reason ?: "none",
            lastRateLimitBypassStatusInternal,
            lastStartAttemptEpochMs
        )

        val continuousHandsFreeActive = (isContinuousModeEnabled() || isPassiveWakeListeningEnabled() || isPassiveWakeSessionActive) &&
            !isAsleep &&
            !isInChatDictationMode
        val allowAcrossTransientFocus = continuousHandsFreeActive && (
            reason == REASON_SCO_DISCONNECT_DEFAULT_ROUTE_FALLBACK ||
                reason == "service_resumed_after_ui_mic"
            )
        if (!continuousHandsFreeActive && !userInitiated && !isInChatDictationMode && (!isWindowFocused || !hasActiveWindowFocus())) {
            Timber.tag(TAG).w(
                "startListening() aborted: no active window focus | state=%s userInitiated=%b",
                entryState.label,
                userInitiated
            )
            recordTrace(
                "START_LISTENING_ABORTED_NO_WINDOW_FOCUS",
                "userInitiated=$userInitiated windowFocused=false bypassStatus=$lastRateLimitBypassStatusInternal"
            )
            return false
        }

        if (!userInitiated && !isInChatDictationMode && !allowAcrossTransientFocus && (isTransientFocusLoss || isTransientAudioFocusLoss)) {
            Timber.tag(TAG).w(
                "startListening() aborted: transient focus loss | transientFocusLoss=%b transientAudioFocusLoss=%b",
                isTransientFocusLoss,
                isTransientAudioFocusLoss
            )
            recordTrace(
                "START_LISTENING_ABORTED_TRANSIENT_FOCUS_LOSS",
                "userInitiated=false isTransientFocusLoss=$isTransientFocusLoss isTransientAudioFocusLoss=$isTransientAudioFocusLoss"
            )
            return false
        }

        val isManualPriorityOverride = userInitiated ||
            isManualHoldActive ||
            reason == "manual_mic_priority_override"
        if (reason == REASON_SERVICE_RESUMED_AFTER_UI_MIC) {
            WakeWordVoiceService.clearDictationHandoffStateInMemory()
            if (!isAsleep &&
                !WakeWordVoiceService.isSleepModeGlobal.value &&
                !_isCriticallyLowBatteryPaused.value &&
                !handsFreeSuspendedForStopSendOrTts.get()
            ) {
                manualStopLatched.set(false)
                isIntentionallyPaused = false
                isInputFocusPaused = false
                isTransientAudioFocusLoss = false
                WakeWordVoiceService.setIntentionallyPaused(false)
            }
        }
        if (isManualPriorityOverride || isInChatDictationMode) {
            if (isManualPriorityOverride) {
                manualStopLatched.set(false)
                handsFreeSuspendedForStopSendOrTts.set(false)
                WakeWordVoiceService.setHandsFreeSuspendedForStopSendOrTts(false, "manual_mic_priority_override")
                WakeWordVoiceService.setManualMicPriorityOverrideActive(true)
                isAsleep = false
                isWaitingForFocusRecovery = false
                transientFocusRecoveryJob?.cancel()
                transientFocusRecoveryJob = null
                cancelProcessingWatchdog()
                isProcessing = false
                isTurnProcessingLocked = false
                lastStartAttemptEpochMs = 0L
                isWindowFocused = true
                isTransientFocusLoss = false
            } else if (isWindowFocused || hasActiveWindowFocus() || isInChatDictationMode) {
                isWindowFocused = true
                isTransientFocusLoss = false
            }
            isTransientAudioFocusLoss = false
            isIntentionallyPaused = false
            isInputFocusPaused = false
            WakeWordVoiceService.clearInputFocusPaused()
            if (!WakeWordVoiceService.isSleepModeGlobal.value && !WakeWordVoiceService.isBatterySaverPausedGlobal.value) {
                WakeWordVoiceService.setIntentionallyPaused(false)
            }
            consecutiveIdleTimeouts = 0
            consecutiveTransientErrors = 0
        }

        if (shouldAbortListening()) {
            val abortGuard = diagnoseAbortGuardReason() ?: "unknown"
            Timber.tag(TAG).w(
                "startListening() aborted by guard=%s | paused=%b asleep=%b processing=%b extGuard=%b hasMicPerm=%b",
                abortGuard,
                isIntentionallyPaused,
                isAsleep,
                isProcessing,
                isExternalGuardBlocked(),
                hasRecordAudioPermission()
            )
            recordTrace(
                "START_LISTENING_ABORTED",
                "guard=$abortGuard userInitiated=$userInitiated reason=${reason ?: "none"} bypassStatus=$lastRateLimitBypassStatusInternal"
            )
            return false
        }

        if (_isListening.value) {
            WakeWordVoiceService.setExternalSpeechRecognizerActive(true, cancelPendingCoordinatorTimers = false)
            refreshMutexSnapshotFlow()
            Timber.tag(TAG).d(
                "startListening() skipped: already active | state=%s userInitiated=%b",
                entryState.label,
                userInitiated
            )
            recordTrace("START_LISTENING_SKIPPED_ALREADY_ACTIVE", "userInitiated=$userInitiated")
            return false
        }

        // Bind extSrActive to all active listening states (PASSIVE_LISTENING and DICTATING)
        // immediately before configuring intents or invoking speechRecognizer.startListening()
        WakeWordVoiceService.setExternalSpeechRecognizerActive(true, cancelPendingCoordinatorTimers = false)
        refreshMutexSnapshotFlow()

        val now = clockMs()
        val elapsedSinceLastStart = now - lastStartAttemptEpochMs
        if (!userInitiated && !isSilenceRollover && lastStartAttemptEpochMs > 0L && elapsedSinceLastStart < MIN_RESTART_DEBOUNCE_MS) {
            val remainingMs = (MIN_RESTART_DEBOUNCE_MS - elapsedSinceLastStart).coerceAtLeast(MIN_RESTART_DEBOUNCE_MS)
            isRateLimiterBypassedInternal = false
            lastRateLimitBypassStatusInternal = "RATE_LIMITED (${remainingMs}ms)"
            Timber.tag(TAG).w(
                "startListening() RATE_LIMITED | elapsedMs=%d minDebounceMs=%d -> rescheduling in %dms",
                elapsedSinceLastStart,
                MIN_RESTART_DEBOUNCE_MS,
                remainingMs
            )
            recordTrace(
                "START_LISTENING_RATE_LIMITED",
                "elapsedMs=$elapsedSinceLastStart schedulingAfterMs=$remainingMs"
            )
            scheduleDebouncedRestart(delayMs = remainingMs)
            return false
        }

        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            if (computeCurrentSpeechLoopUiState() == SpeechLoopUiState.PAUSED_OR_IDLE) {
                WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
            }
            WakeWordVoiceService.lastSameProcessSpeechRecognizerStartEpochMs = 0L
            refreshMutexSnapshotFlow()
            Timber.tag(TAG).w("startListening() unavailable: SpeechRecognizer.isRecognitionAvailable=false")
            recordTrace("START_LISTENING_UNAVAILABLE", "SpeechRecognizer.isRecognitionAvailable=false")
            return false
        }

        if (!isOnMainThread()) {
            recordTrace(
                "START_LISTENING_MARSHAL_TO_MAIN",
                "userInitiated=$userInitiated called off main thread; marshaling to mainDispatcher",
                warnIfOffMain = true
            )
            scope.launch(mainDispatcher) {
                startListening(
                    userInitiated = userInitiated,
                    bypassRateLimit = bypassRateLimit,
                    reason = reason
                )
            }
            return true
        }

        if (!continuousHandsFreeActive && !userInitiated && !isInChatDictationMode && (!isWindowFocused || !hasActiveWindowFocus())) {
            recordTrace(
                "START_LISTENING_ABORTED_NO_WINDOW_FOCUS",
                "userInitiated=$userInitiated lost window focus before start"
            )
            return false
        }

        return try {
            WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
            WakeWordVoiceService.setExternalSpeechRecognizerActive(true, cancelPendingCoordinatorTimers = false)
            if (preferBuiltInMicProvider()) {
                AudioRouteMonitor.lockAudioManagerToBuiltInMicIfPreferred(appContext, preferBuiltInMic = true)
            }
            onPrepareHardwareBeforeStart()
            if (!isInChatDictationMode &&
                !WakeWordVoiceService.isSleepModeGlobal.value &&
                !WakeWordVoiceService.isBatterySaverPausedGlobal.value &&
                !handsFreeSuspendedForStopSendOrTts.get()
            ) {
                WakeWordVoiceService.ensurePassiveStandbyAudioFocusHeld(appContext)
            }
            AudioStateMediator.updateMicOwner(
                if (isInChatDictationMode) VoiceMicOwner.DICTATING else VoiceMicOwner.COORDINATOR_PASSIVE
            )
            val sessionToken = nextGlobalSessionId()
            boundListenerSessionId = sessionToken
            isPassiveWakeSessionActive = !isInChatDictationMode
            lastStartAttemptEpochMs = now
            isWaitingForFocusRecovery = false
            transientFocusRecoveryJob?.cancel()
            transientFocusRecoveryJob = null
            muteSystemStreamForStartChime()
            val intent = createRecognizerIntent()
            val startedInService = WakeWordVoiceService.startCoordinatorSpeechSession(
                context = appContext,
                recognizerIntent = intent,
                sessionId = sessionToken,
                isDictating = isInChatDictationMode
            )
            if (!startedInService) {
                restoreSystemStreamAfterStartChime()
                isRecognizerSessionActive = false
                _isListening.value = false
                AudioStateMediator.updateMicOwner(
                    if (handsFreeSuspendedForStopSendOrTts.get()) VoiceMicOwner.TTS_YIELD else VoiceMicOwner.NONE
                )
                refreshMutexSnapshotFlow()
                recordTrace(
                    "START_LISTENING_SERVICE_REJECTED_PAUSED",
                    "sessionId=$sessionToken dictating=$isInChatDictationMode"
                )
                return false
            }
            hasActiveLivenessCycle = true
            sawNonZeroRmsInCurrentCycle = false
            isRecognizerSessionActive = true
            _isListening.value = true
            if (isInChatDictationMode) {
                armOrResetMidSpeechStallWatchdog("start_listening_dictation")
            }
            refreshMutexSnapshotFlow()
            val activeState = computeCurrentSpeechLoopUiState()
            Timber.tag(TAG).d(
                "startListening() SUCCESS | transition: %s -> %s | userInitiated=%b bypassRateLimit=%b reason=%s rateLimiterStatus=%s",
                entryState.label,
                activeState.label,
                userInitiated,
                isSilenceRollover,
                reason ?: "none",
                lastRateLimitBypassStatusInternal
            )
            recordTrace(
                "START_LISTENING_SUCCESS",
                "userInitiated=$userInitiated bypassRateLimit=$isSilenceRollover reason=${reason ?: "none"} state=${activeState.name}"
            )
            onReadyStateChanged(
                true,
                if (isInChatDictationMode) {
                    "Dictating into chat composer..."
                } else {
                    "Listening for wake word (SpeechRecognizer)..."
                }
            )
            true
        } catch (e: Exception) {
            restoreSystemStreamAfterStartChime()
            Timber.tag(TAG).e(e, "startListening() exception: %s", e.message)
            recordTrace("START_LISTENING_EXCEPTION", "error=${e.message}", warnIfOffMain = true)
            VoiceCrashlyticsMonitor.recordVoiceException(
                component = "SpeechRecognitionCoordinator",
                operation = "startListening",
                throwable = e,
                metadata = mapOf(
                    "user_initiated" to userInitiated.toString(),
                    "dictating" to isInChatDictationMode.toString()
                )
            )
            _isListening.value = false
            setInChatDictationMode(false)
            onReadyStateChanged(false, "SpeechRecognizer unavailable")
            false
        }
    }

    /**
     * Re-arms the listening loop after [delayMs].
     * When [reason] is [REASON_SILENCE_TIMEOUT_LOOP], uses the exact [delayMs] (`150ms` default)
     * without enforcing the `1500ms` minimum debounce and bypasses the `startListening()` rate-limiter.
     */
    fun scheduleRestart(
        delayMs: Long = SILENCE_TIMEOUT_ROLLOVER_DELAY_MS,
        reason: String = REASON_SILENCE_TIMEOUT_LOOP
    ) {
        if (isPausedOrHaltedForRestart()) {
            restartJob?.cancel()
            restartJob = null
            pendingRestartReason = null
            WakeWordVoiceService.cancelScheduledServiceSpeechRestarts("paused_reject:$reason")
            recordTrace(
                "SCHEDULE_RESTART_REJECTED_PAUSED",
                "reason=$reason paused=$isIntentionallyPaused manualStop=${manualStopLatched.get()} asleep=$isAsleep suspended=${isHandsFreeSuspendedForStopSendOrTts}"
            )
            return
        }
        if (reason == REASON_DICTATION_PHRASE_CONTINUATION && isAwaitingModelOrTtsCompletion()) {
            lastBypassReasonInternal = reason
            isRateLimiterBypassedInternal = false
            lastRateLimitBypassStatusInternal = "REJECTED_PROCESSING ($REASON_DICTATION_PHRASE_CONTINUATION)"
            recordTrace(
                "DICTATION_CONTINUATION_BYPASS_REJECTED_PROCESSING",
                "reason=$reason pipeline=${_speechPipelineState.value.name} isProcessing=$isProcessing turnLocked=$isTurnProcessingLocked extGuard=${isExternalGuardBlocked()}"
            )
            return
        }
        if (isManualHoldActive) {
            if (isAwaitingModelOrTtsCompletion()) {
                recordTrace(
                    "DICTATION_CONTINUATION_BYPASS_REJECTED_PROCESSING",
                    "manualHold=true reason=$reason pipeline=${_speechPipelineState.value.name} isProcessing=$isProcessing"
                )
                return
            }
            consecutiveDictationContinuationBypasses = 0
            scheduleDebouncedRestart(
                delayMs = 0L,
                reason = reason,
                enforceMinDebounce = false
            )
            return
        }
        if (reason == REASON_DICTATION_PHRASE_CONTINUATION) {
            consecutiveDictationContinuationBypasses += 1
            if (consecutiveDictationContinuationBypasses > MAX_DICTATION_CONTINUATION_BYPASSES) {
                isRateLimiterBypassedInternal = false
                lastBypassReasonInternal = reason
                lastRateLimitBypassStatusInternal = "CAPPED ($REASON_DICTATION_PHRASE_CONTINUATION)"
                recordTrace(
                    "DICTATION_CONTINUATION_BYPASS_CAPPED",
                    "bypasses=$consecutiveDictationContinuationBypasses max=$MAX_DICTATION_CONTINUATION_BYPASSES -> auto-finalizing accumulated transcript"
                )
                finalizeAccumulatedDictation(reason = "dictation_continuation_cap_exhausted")
                return
            }
            scheduleDebouncedRestart(
                delayMs = delayMs,
                reason = reason,
                enforceMinDebounce = false
            )
            return
        }
        val isFastRollover = reason == REASON_SILENCE_TIMEOUT_LOOP ||
            reason == REASON_SCO_DISCONNECT_DEFAULT_ROUTE_FALLBACK ||
            reason == "error_audio_bluetooth_recovery" ||
            reason == "processing_watchdog_timeout_recovery" ||
            reason.startsWith("bluetooth_route_handoff")
        scheduleDebouncedRestart(
            delayMs = delayMs,
            reason = reason,
            enforceMinDebounce = !isFastRollover
        )
    }

    /**
     * Schedules a debounced auto-restart of [SpeechRecognizer].
     * Enforces a minimum delay of [MIN_RESTART_DEBOUNCE_MS] (`1500ms`) unless [enforceMinDebounce]
     * is `false` (such as during a `150ms` `"silence_timeout_loop"` rollover or Bluetooth route recovery),
     * and re-verifies all guards before starting.
     */
    fun scheduleDebouncedRestart(
        delayMs: Long = DEFAULT_RESTART_DEBOUNCE_MS,
        reason: String? = null,
        enforceMinDebounce: Boolean = reason != REASON_SILENCE_TIMEOUT_LOOP
    ) {
        if (isPausedOrHaltedForRestart()) {
            restartJob?.cancel()
            restartJob = null
            pendingRestartReason = null
            WakeWordVoiceService.cancelScheduledServiceSpeechRestarts("paused_reject:${reason ?: "default"}")
            recordTrace(
                "SCHEDULE_RESTART_REJECTED_PAUSED",
                "delayMs=$delayMs reason=${reason ?: "default"} paused=$isIntentionallyPaused manualStop=${manualStopLatched.get()} asleep=$isAsleep suspended=${isHandsFreeSuspendedForStopSendOrTts}"
            )
            return
        }
        if (reason == REASON_DICTATION_PHRASE_CONTINUATION && isAwaitingModelOrTtsCompletion()) {
            lastBypassReasonInternal = reason
            isRateLimiterBypassedInternal = false
            lastRateLimitBypassStatusInternal = "REJECTED_PROCESSING ($REASON_DICTATION_PHRASE_CONTINUATION)"
            recordTrace(
                "DICTATION_CONTINUATION_BYPASS_REJECTED_PROCESSING",
                "delayMs=$delayMs reason=$reason pipeline=${_speechPipelineState.value.name} isProcessing=$isProcessing turnLocked=$isTurnProcessingLocked"
            )
            return
        }
        restartJob?.cancel()
        restartJob = null
        pendingRestartReason = null

        val manualHoldBypass = isManualHoldActive
        val isCappedDictationContinuation = !manualHoldBypass &&
            reason == REASON_DICTATION_PHRASE_CONTINUATION &&
            consecutiveDictationContinuationBypasses > MAX_DICTATION_CONTINUATION_BYPASSES
        if (isCappedDictationContinuation) {
            isRateLimiterBypassedInternal = false
            lastBypassReasonInternal = reason
            lastRateLimitBypassStatusInternal = "CAPPED ($REASON_DICTATION_PHRASE_CONTINUATION)"
            recordTrace(
                "DICTATION_CONTINUATION_BYPASS_CAPPED",
                "bypasses=$consecutiveDictationContinuationBypasses max=$MAX_DICTATION_CONTINUATION_BYPASSES -> auto-finalizing accumulated transcript"
            )
            finalizeAccumulatedDictation(reason = "dictation_continuation_cap_exhausted")
            return
        }

        val passiveOrContinuousActive = isContinuousModeEnabled() ||
            isPassiveWakeListeningEnabled() ||
            isPassiveWakeSessionActive ||
            isInChatDictationMode
        val allowAcrossTransientFocus = reason == REASON_SCO_DISCONNECT_DEFAULT_ROUTE_FALLBACK
        val abortGuard = diagnoseAbortGuardReason()
        if ((!allowAcrossTransientFocus && isTransientFocusLoss) || isTransientAudioFocusLoss || abortGuard != null || !passiveOrContinuousActive) {
            recordTrace(
                "SCHEDULE_RESTART_SKIPPED",
                "delayMs=$delayMs reason=${reason ?: "default"} abortGuard=${abortGuard ?: "none"} transientLoss=$isTransientFocusLoss transientAudioLoss=$isTransientAudioFocusLoss continuous=$passiveOrContinuousActive"
            )
            return
        }

        val isSilenceRollover = manualHoldBypass || !enforceMinDebounce || reason == REASON_SILENCE_TIMEOUT_LOOP
        val safeDelayMs = when {
            manualHoldBypass -> 0L
            isSilenceRollover -> delayMs.coerceAtLeast(0L)
            else -> delayMs.coerceAtLeast(MIN_RESTART_DEBOUNCE_MS)
        }
        if (isSilenceRollover) {
            isRateLimiterBypassedInternal = true
            val resolvedReason = if (manualHoldBypass) {
                reason ?: "manual_hold_override"
            } else {
                reason ?: REASON_SILENCE_TIMEOUT_LOOP
            }
            lastBypassReasonInternal = resolvedReason
            lastRateLimitBypassStatusInternal = "BYPASSED ($resolvedReason)"
        } else {
            isRateLimiterBypassedInternal = false
            lastBypassReasonInternal = reason
            lastRateLimitBypassStatusInternal = if (isCappedDictationContinuation) {
                "CAPPED ($REASON_DICTATION_PHRASE_CONTINUATION)"
            } else {
                "NORMAL"
            }
        }
        Timber.tag(TAG).d(
            "scheduleDebouncedRestart() queued | safeDelayMs=%d reason=%s isSilenceRollover=%b bypassStatus=%s",
            safeDelayMs,
            reason ?: "default",
            isSilenceRollover,
            lastRateLimitBypassStatusInternal
        )
        val traceDetails = if (!reason.isNullOrBlank()) {
            "safeDelayMs=$safeDelayMs reason=\"$reason\""
        } else {
            "safeDelayMs=$safeDelayMs"
        }
        recordTrace("SCHEDULE_RESTART_QUEUED", traceDetails)
        val expectedRestartSessionId = activeSessionId.get()
        pendingRestartReason = reason
        restartJob = scope.launch(mainDispatcher) {
            delay(safeDelayMs)
            pendingRestartReason = null
            if (expectedRestartSessionId != activeSessionId.get() ||
                isPausedOrHaltedForRestart()
            ) {
                recordTrace(
                    "SCHEDULE_RESTART_DROPPED_INVALIDATED_SESSION",
                    "afterDelayMs=$safeDelayMs reason=${reason ?: "default"} expectedSession=$expectedRestartSessionId currentSession=${activeSessionId.get()} manualStop=${manualStopLatched.get()} suspended=${handsFreeSuspendedForStopSendOrTts.get()} paused=$isIntentionallyPaused"
                )
                return@launch
            }
            if (reason == REASON_DICTATION_PHRASE_CONTINUATION && isAwaitingModelOrTtsCompletion()) {
                lastBypassReasonInternal = reason
                isRateLimiterBypassedInternal = false
                lastRateLimitBypassStatusInternal = "REJECTED_PROCESSING ($REASON_DICTATION_PHRASE_CONTINUATION)"
                recordTrace(
                    "DICTATION_CONTINUATION_BYPASS_REJECTED_PROCESSING",
                    "atFire=true afterDelayMs=$safeDelayMs reason=$reason pipeline=${_speechPipelineState.value.name}"
                )
                return@launch
            }
            val stillActive = isContinuousModeEnabled() ||
                isPassiveWakeListeningEnabled() ||
                isPassiveWakeSessionActive ||
                isInChatDictationMode
            if ((allowAcrossTransientFocus || !isTransientFocusLoss) && !isTransientAudioFocusLoss && !shouldAbortListening() && stillActive && !_isListening.value) {
                if (isSilenceRollover) {
                    lastStartAttemptEpochMs = 0L
                }
                Timber.tag(TAG).d(
                    "scheduleDebouncedRestart() firing after %dms | reason=%s bypassRateLimit=%b",
                    safeDelayMs,
                    reason ?: "default",
                    isSilenceRollover
                )
                recordTrace(
                    "SCHEDULE_RESTART_FIRING",
                    if (!reason.isNullOrBlank()) "afterDelayMs=$safeDelayMs reason=\"$reason\"" else "afterDelayMs=$safeDelayMs"
                )
                val allowUserInitiatedBypass = isInChatDictationMode && !isCappedDictationContinuation
                startListening(
                    userInitiated = allowUserInitiatedBypass,
                    bypassRateLimit = isSilenceRollover,
                    reason = reason
                )
            } else {
                Timber.tag(TAG).w(
                    "scheduleDebouncedRestart() cancelled at fire | afterDelayMs=%d reason=%s transientLoss=%b transientAudioLoss=%b stillActive=%b isListening=%b",
                    safeDelayMs,
                    reason ?: "default",
                    isTransientFocusLoss,
                    isTransientAudioFocusLoss,
                    stillActive,
                    _isListening.value
                )
                recordTrace(
                    "SCHEDULE_RESTART_CANCELLED_AT_FIRE",
                    "afterDelayMs=$safeDelayMs reason=${reason ?: "default"} transientLoss=$isTransientFocusLoss transientAudioLoss=$isTransientAudioFocusLoss continuous=$stillActive"
                )
            }
        }
    }

    /**
     * Dedicated [AudioManager.OnAudioFocusChangeListener] for [SpeechRecognizer] audio focus handling.
     */
    val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        handleAudioFocusChange(focusChange)
    }

    /**
     * Cancels the active [SpeechRecognizer] session immediately on transient audio focus loss
     * (`AUDIOFOCUS_LOSS_TRANSIENT = -2`) without calling `stopListening()` or triggering an immediate restart.
     */
    private fun cancelRecognizerOnTransientAudioFocusLoss() {
        restartJob?.cancel()
        restartJob = null
        wakeHandoffSettleJob?.cancel()
        wakeHandoffSettleJob = null
        trailingSilenceDebounceJob?.cancel()
        trailingSilenceDebounceJob = null
        lastPartialCandidates = emptyList()
        isRecognizerSessionActive = false
        _isListening.value = false
        _liveRmsDb.value = 0f
        AudioStateMediator.updateAudioFocusHeld(false)
        AudioStateMediator.updateMicOwner(VoiceMicOwner.NONE)
        restoreSystemStreamAfterStartChime()
        WakeWordVoiceService.cancelCoordinatorSpeechSession(
            reason = "transient_audio_focus_loss",
            destroyInstance = false
        )
    }

    /**
     * Handles AudioManager audio focus transitions for SpeechRecognizer:
     * - On [AudioManager.AUDIOFOCUS_LOSS_TRANSIENT] (`-2`, and [AudioManager.AUDIOFOCUS_LOSS] `-1`),
     *   sets [isTransientAudioFocusLoss] = `true` and calls `SpeechRecognizer.cancel()` — does NOT restart immediately.
     * - Does NOT yield on [AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK].
     * - On [AudioManager.AUDIOFOCUS_GAIN] (`1`) or [AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK],
     *   checks [isTransientAudioFocusLoss] and schedules a debounced re-arm while retaining
     *   passive `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` when Hands-Free standby is active.
     */
    fun handleAudioFocusChange(focusChange: Int) {
        val responseLabel = WakeWordVoiceService.formatAudioFocusChange(focusChange)
        val nowWallMs = System.currentTimeMillis()
        val sameProcessServiceFocusBounce =
            WakeWordVoiceService.lastSameProcessServiceAudioFocusRequestEpochMs > 0L &&
                (nowWallMs - WakeWordVoiceService.lastSameProcessServiceAudioFocusRequestEpochMs) in 0L..750L
        val sameProcessSrFocusBounce =
            WakeWordVoiceService.lastSameProcessSpeechRecognizerStartEpochMs > 0L &&
                (nowWallMs - WakeWordVoiceService.lastSameProcessSpeechRecognizerStartEpochMs) in 0L..750L

        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (sameProcessServiceFocusBounce || sameProcessSrFocusBounce) {
                    recordTrace(
                        "AUDIOFOCUS_SAME_PROCESS_BOUNCE_IGNORED",
                        "response=$responseLabel focusChange=$focusChange sameProcessServiceBounce=$sameProcessServiceFocusBounce sameProcessSrBounce=$sameProcessSrFocusBounce -> keeping SpeechRecognizer active"
                    )
                    return
                }
                isTransientAudioFocusLoss = true
                com.example.profile.AcousticProfileVaultManager.recordAudioFocusInterruption(
                    detail = "Coordinator:$responseLabel",
                    context = appContext
                )
                recordTrace(
                    "AUDIOFOCUS_YIELD",
                    "response=$responseLabel focusChange=$focusChange isTransientAudioFocusLoss=true -> calling SpeechRecognizer.cancel() without immediate restart"
                )
                cancelRecognizerOnTransientAudioFocusLoss()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                isTransientAudioFocusLoss = true
                com.example.profile.AcousticProfileVaultManager.recordAudioFocusInterruption(
                    detail = "Coordinator:$responseLabel",
                    context = appContext
                )
                recordTrace(
                    "AUDIOFOCUS_YIELD",
                    "response=$responseLabel focusChange=$focusChange isTransientAudioFocusLoss=true -> calling SpeechRecognizer.cancel() without immediate restart"
                )
                cancelRecognizerOnTransientAudioFocusLoss()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                recordTrace(
                    "AUDIOFOCUS_CAN_DUCK_IGNORED",
                    "response=$responseLabel focusChange=$focusChange -> keeping SpeechRecognizer active without yielding"
                )
            }
            AudioManager.AUDIOFOCUS_GAIN,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE -> {
                val hadGenuineLoss = isTransientAudioFocusLoss || isTransientFocusLoss || isWaitingForFocusRecovery
                isTransientAudioFocusLoss = false
                isWaitingForFocusRecovery = false
                AudioStateMediator.updateAudioFocusHeld(true)
                if (!hadGenuineLoss && (
                        _isListening.value ||
                            sameProcessServiceFocusBounce ||
                            sameProcessSrFocusBounce ||
                            WakeWordVoiceService.isExternalSpeechRecognizerActive.value ||
                            isActivelyOwningForegroundMic
                        )
                ) {
                    recordTrace(
                        "AUDIOFOCUS_SAME_PROCESS_GAIN_IGNORED",
                        "response=$responseLabel focusChange=$focusChange isListening=${_isListening.value} extSrActive=${WakeWordVoiceService.isExternalSpeechRecognizerActive.value} coordinatorOwns=${isActivelyOwningForegroundMic}"
                    )
                    return
                }
                val shouldRearmAfterLoss = hadGenuineLoss || !_isListening.value
                if (shouldRearmAfterLoss) {
                    recordTrace(
                        "AUDIOFOCUS_GAIN_DEBOUNCE",
                        "response=$responseLabel focusChange=$focusChange -> scheduling 500ms debounced re-arm"
                    )
                    scheduleAudioFocusGainRearm(
                        delayMs = AUDIOFOCUS_GAIN_REARM_DEBOUNCE_MS,
                        ignoreSameProcessBounce = hadGenuineLoss
                    )
                }
                if (!isInChatDictationMode &&
                    (isContinuousModeEnabled() || isPassiveWakeListeningEnabled() || isPassiveWakeSessionActive) &&
                    !shouldAbortListening()
                ) {
                    WakeWordVoiceService.ensurePassiveStandbyAudioFocusHeld(appContext)
                }
            }
            else -> {
                recordTrace(
                    "AUDIOFOCUS_CALLBACK_UNHANDLED",
                    "response=$responseLabel focusChange=$focusChange"
                )
            }
        }
    }

    /**
     * Schedules a 500ms debounced re-arm of [SpeechRecognizer] when audio focus is regained
     * ([AudioManager.AUDIOFOCUS_GAIN]).
     * Guarded against both `isExternalSpeechRecognizerActive` (when already listening) and active
     * foreground coordinator ownership / same-process `SERVICE_AUDIOFOCUS_REQUEST` bounces.
     */
    @JvmOverloads
    fun scheduleAudioFocusGainRearm(
        delayMs: Long = AUDIOFOCUS_GAIN_REARM_DEBOUNCE_MS,
        ignoreSameProcessBounce: Boolean = false
    ) {
        val nowWallMs = System.currentTimeMillis()
        val sameProcessServiceBounce = !ignoreSameProcessBounce &&
            WakeWordVoiceService.lastSameProcessServiceAudioFocusRequestEpochMs > 0L &&
            (nowWallMs - WakeWordVoiceService.lastSameProcessServiceAudioFocusRequestEpochMs) in 0L..750L
        if (_isListening.value ||
            (WakeWordVoiceService.isExternalSpeechRecognizerActive.value && (_isListening.value || hasPendingRestart)) ||
            sameProcessServiceBounce
        ) {
            recordTrace(
                "AUDIOFOCUS_GAIN_REARM_SKIPPED_COORDINATOR_OWNED",
                "delayMs=$delayMs isListening=${_isListening.value} extSrActive=${WakeWordVoiceService.isExternalSpeechRecognizerActive.value} hasPendingRestart=$hasPendingRestart sameProcessBounce=$sameProcessServiceBounce"
            )
            return
        }

        restartJob?.cancel()
        restartJob = null

        isTransientAudioFocusLoss = false
        if (isWindowFocused) {
            isTransientFocusLoss = false
        }
        val passiveOrContinuousActive = isContinuousModeEnabled() ||
            isPassiveWakeListeningEnabled() ||
            isPassiveWakeSessionActive ||
            isInChatDictationMode
        if (isTransientFocusLoss || isTransientAudioFocusLoss || shouldAbortListening() || !passiveOrContinuousActive) {
            recordTrace(
                "AUDIOFOCUS_GAIN_REARM_SKIPPED",
                "delayMs=$delayMs transientLoss=$isTransientFocusLoss transientAudioLoss=$isTransientAudioFocusLoss continuous=$passiveOrContinuousActive"
            )
            return
        }

        val safeDelayMs = delayMs.coerceAtLeast(AUDIOFOCUS_GAIN_REARM_DEBOUNCE_MS)
        recordTrace("AUDIOFOCUS_GAIN_REARM_QUEUED", "debounceMs=$safeDelayMs")
        restartJob = scope.launch(mainDispatcher) {
            delay(safeDelayMs)
            val stillActive = isContinuousModeEnabled() ||
                isPassiveWakeListeningEnabled() ||
                isPassiveWakeSessionActive ||
                isInChatDictationMode
            if (!isTransientFocusLoss && !isTransientAudioFocusLoss && !shouldAbortListening() && stillActive && !_isListening.value) {
                lastStartAttemptEpochMs = 0L
                recordTrace("AUDIOFOCUS_GAIN_REARM_FIRING", "afterDebounceMs=$safeDelayMs")
                startListening(userInitiated = isInChatDictationMode, bypassRateLimit = isInChatDictationMode)
            } else {
                recordTrace(
                    "AUDIOFOCUS_GAIN_REARM_CANCELLED_AT_FIRE",
                    "afterDebounceMs=$safeDelayMs transientLoss=$isTransientFocusLoss transientAudioLoss=$isTransientAudioFocusLoss continuous=$stillActive"
                )
            }
        }
    }

    /**
     * Stops active listening, cancels any pending debounced restart job, and restores system audio.
     * Deduplicated so redundant stop calls when already stopped/stopping are ignored without duplicate
     * RecognitionService binder calls or 4x STOP_LISTENING trace bursts.
     */
    fun stopListening(markIntentionallyPaused: Boolean = true) {
        val wasAlreadyIntentionallyPaused = isIntentionallyPaused
        val wasListening = _isListening.value
        val hadActiveSession = wasListening || isRecognizerSessionActive

        if (markIntentionallyPaused) {
            nextGlobalSessionId()
            boundListenerSessionId = -1L
            manualStopLatched.set(true)
            isIntentionallyPaused = true
            isPassiveWakeSessionActive = false
            isWaitingForFocusRecovery = false
            clearWakeHandoffLatch(reason = "stop_intentionally_paused")
            setInChatDictationMode(false, forceClearWakeLatch = true)
        }
        cancelMidSpeechStallWatchdog()
        if (markIntentionallyPaused || (!isInChatDictationMode && !isWakeHandoffLatched)) {
            wakeHandoffSettleJob?.cancel()
            wakeHandoffSettleJob = null
        }
        if (markIntentionallyPaused || !isInChatDictationMode) {
            clearDictationSilencePromptInternal()
        }
        if (markIntentionallyPaused || isIntentionallyPaused || isAsleep) {
            WakeWordVoiceService.setManualMicPriorityOverrideActive(false)
            WakeWordVoiceService.isForegroundCoordinatorListening = false
            WakeWordVoiceService.isForegroundCoordinatorOwningMic = false
            WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
            AudioStateMediator.updateMicOwner(
                if (handsFreeSuspendedForStopSendOrTts.get()) VoiceMicOwner.TTS_YIELD else VoiceMicOwner.NONE
            )
        }
        transientFocusRecoveryJob?.cancel()
        transientFocusRecoveryJob = null
        restartJob?.cancel()
        restartJob = null
        pendingRestartReason = null
        WakeWordVoiceService.cancelScheduledServiceSpeechRestarts("stop_listening")
        if (markIntentionallyPaused) {
            scoDisconnectDebounceJob?.cancel()
            scoDisconnectDebounceJob = null
        }
        trailingSilenceDebounceJob?.cancel()
        trailingSilenceDebounceJob = null
        speechBoundary250msJob?.cancel()
        speechBoundary250msJob = null
        dictationSilenceTimerJob?.cancel()
        dictationSilenceTimerJob = null
        lastPartialCandidates = emptyList()
        isRecognizerSessionActive = false
        hasActiveLivenessCycle = false
        sawNonZeroRmsInCurrentCycle = false
        consecutiveZeroRmsCycles = 0
        _isListening.value = false
        _liveRmsDb.value = 0f
        WakeWordVoiceService.lastSameProcessSpeechRecognizerStartEpochMs = 0L
        restoreSystemStreamAfterStartChime()
        refreshMutexSnapshotFlow()

        val hadHostedRecognizer = WakeWordVoiceService.hasActiveServiceSpeechRecognizer
        if (!hadActiveSession && (!markIntentionallyPaused || (!hadHostedRecognizer && wasAlreadyIntentionallyPaused))) {
            return
        }

        recordTrace(
            "STOP_LISTENING",
            "markIntentionallyPaused=$markIntentionallyPaused wasListening=$wasListening extSrActive=${WakeWordVoiceService.isExternalSpeechRecognizerActive.value}",
            warnIfOffMain = true
        )
        if (markIntentionallyPaused) {
            WakeWordVoiceService.destroyCoordinatorSpeechRecognizer(
                reason = "coordinator_stop_listening_paused",
                markPaused = true
            )
        } else if (hadActiveSession) {
            WakeWordVoiceService.cancelCoordinatorSpeechSession(
                reason = "coordinator_stop_listening_transient",
                destroyInstance = false
            )
        }
    }

    /**
     * Destroys and nulls out the current [SpeechRecognizer] instance without setting
     * [isIntentionallyPaused], allowing a clean recreation on the next [startListening] call
     * (e.g., after `ERROR_CLIENT(5)` during Hands-Free Mode).
     */
    internal fun resetRecognizerInstanceInternal() {
        val now = clockMs()
        if (rapidRecreationWindowStartMs == 0L || (now - rapidRecreationWindowStartMs) > RAPID_RECREATION_WINDOW_MS) {
            rapidRecreationWindowStartMs = now
            rapidRecreationWindowCount = 0
        }
        if (rapidRecreationWindowCount >= MAX_RAPID_RECOGNIZER_RECREATIONS) {
            recordTrace(
                "RESET_RECOGNIZER_CAPPED",
                "rapidWindowCount=$rapidRecreationWindowCount max=$MAX_RAPID_RECOGNIZER_RECREATIONS totalRecreations=$recognizerRecreationCount -> blocking recreation loop",
                warnIfOffMain = true
            )
            return
        }
        rapidRecreationWindowCount++
        recognizerRecreationCount++
        isRecognizerSessionActive = false
        val hadInstance = WakeWordVoiceService.hasActiveServiceSpeechRecognizer
        recordTrace(
            "RESET_RECOGNIZER_INSTANCE",
            "recreationCount=$recognizerRecreationCount rapidWindowCount=$rapidRecreationWindowCount hadInstance=$hadInstance",
            warnIfOffMain = true
        )
        WakeWordVoiceService.destroyCoordinatorSpeechRecognizer(
            reason = "coordinator_reset_recognizer_instance",
            markPaused = false
        )
    }

    /**
     * Destroys the underlying [SpeechRecognizer] instance and fully releases the Processing Mutex
     * (`isProcessing = false`) and all pending jobs when the feature is turned off or backgrounded.
     */
    fun destroy(markIntentionallyPaused: Boolean = true) {
        isDestroyedInstance = true
        nextGlobalSessionId()
        boundListenerSessionId = -1L
        serviceBridgeScope.cancel()
        if (markIntentionallyPaused) {
            manualStopLatched.set(true)
        }
        cancelMidSpeechStallWatchdog()
        destroyCount++
        if (isBatteryReceiverRegistered) {
            isBatteryReceiverRegistered = false
            runCatching { appContext.unregisterReceiver(criticalBatteryReceiver) }
        }
        windowFocusDebounceJob?.cancel()
        windowFocusDebounceJob = null
        transientFocusRecoveryJob?.cancel()
        transientFocusRecoveryJob = null
        clearWakeHandoffLatch(reason = "destroy")
        isWaitingForFocusRecovery = false
        rapidRecreationWindowStartMs = 0L
        rapidRecreationWindowCount = 0
        restartJob?.cancel()
        restartJob = null
        pendingRestartReason = null
        scoDisconnectDebounceJob?.cancel()
        scoDisconnectDebounceJob = null
        trailingSilenceDebounceJob?.cancel()
        trailingSilenceDebounceJob = null
        clearAccumulatedDictationState()
        cancelProcessingWatchdog()
        dictationInPlaceTransitionAtMs = 0L
        lastWakeHandoffDictationStartAtMs = 0L
        lastPartialCandidates = emptyList()
        isRecognizerSessionActive = false
        hasActiveLivenessCycle = false
        sawNonZeroRmsInCurrentCycle = false
        consecutiveZeroRmsCycles = 0
        isProcessing = false
        isTurnProcessingLocked = false
        setManualHoldActive(false, reason = "destroy")
        setInChatDictationMode(false, forceClearWakeLatch = true)
        if (markIntentionallyPaused) {
            isIntentionallyPaused = true
            isPassiveWakeSessionActive = false
        }
        WakeWordVoiceService.isForegroundCoordinatorListening = false
        WakeWordVoiceService.isForegroundCoordinatorOwningMic = false
        WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
        _isListening.value = false
        _liveRmsDb.value = 0f
        restoreSystemStreamAfterStartChime()
        recordTrace(
            "DESTROY",
            "markIntentionallyPaused=$markIntentionallyPaused isProcessing=false destroyCount=$destroyCount extSrActive=false destroying SpeechRecognizer instance",
            warnIfOffMain = true
        )
        WakeWordVoiceService.destroyCoordinatorSpeechRecognizer(
            reason = "coordinator_destroy",
            markPaused = markIntentionallyPaused
        )
        if (markIntentionallyPaused) {
            WakeWordVoiceService.abandonCompanionPassiveAudioFocusIfAny(appContext)
        }
        refreshMutexSnapshotFlow()
    }

    /**
     * The refactored [RecognitionListener] with debounced error handling, idle cutoff threshold,
     * `isIntentionallyPaused` / sleep / processing guards, `STREAM_SYSTEM` chime restoration,
     * and full callback-chain thread/mutex diagnostic tracing.
     */
    internal fun createSessionBoundRecognitionListener(sessionToken: Long): RecognitionListener =
        object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (!isSessionTokenActiveForCallbacks(sessionToken)) return
                recognitionListener.onReadyForSpeech(params)
            }

            override fun onBeginningOfSpeech() {
                if (!isSessionTokenActiveForCallbacks(sessionToken)) return
                recognitionListener.onBeginningOfSpeech()
            }

            override fun onRmsChanged(rmsdB: Float) {
                if (!isSessionTokenActiveForCallbacks(sessionToken)) return
                recognitionListener.onRmsChanged(rmsdB)
            }

            override fun onBufferReceived(buffer: ByteArray?) {
                if (!isSessionTokenActiveForCallbacks(sessionToken)) return
                recognitionListener.onBufferReceived(buffer)
            }

            override fun onEndOfSpeech() {
                if (!isSessionTokenActiveForCallbacks(sessionToken)) return
                recognitionListener.onEndOfSpeech()
            }

            override fun onError(error: Int) {
                if (!isSessionTokenActiveForCallbacks(sessionToken)) return
                recognitionListener.onError(error)
            }

            override fun onResults(results: Bundle?) {
                if (!isSessionTokenActiveForCallbacks(sessionToken)) return
                recognitionListener.onResults(results)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (!isSessionTokenActiveForCallbacks(sessionToken)) return
                recognitionListener.onPartialResults(partialResults)
            }

            override fun onEvent(eventType: Int, params: Bundle?) {
                if (!isSessionTokenActiveForCallbacks(sessionToken)) return
                recognitionListener.onEvent(eventType, params)
            }
        }

    /**
     * The refactored [RecognitionListener] with debounced error handling, idle cutoff threshold,
     * `isIntentionallyPaused` / sleep / processing guards, `STREAM_SYSTEM` chime restoration,
     * and full callback-chain thread/mutex diagnostic tracing.
     */
    val recognitionListener: RecognitionListener = object : RecognitionListener {

        override fun onReadyForSpeech(params: Bundle?) {
            if (!isSessionTokenActiveForCallbacks()) {
                restoreSystemStreamAfterStartChime()
                return
            }
            val bypassPauseForManualMic = (isManualHoldActive ||
                isInChatDictationMode ||
                lastBypassReasonInternal == "manual_mic_priority_override") &&
                !isAsleep &&
                !WakeWordVoiceService.isSleepModeGlobal.value &&
                !_isCriticallyLowBatteryPaused.value &&
                !manualStopLatched.get() &&
                !handsFreeSuspendedForStopSendOrTts.get()
            if (bypassPauseForManualMic) {
                isIntentionallyPaused = false
                isInputFocusPaused = false
                WakeWordVoiceService.clearInputFocusPaused()
                if (!WakeWordVoiceService.isSleepModeGlobal.value && !WakeWordVoiceService.isBatterySaverPausedGlobal.value) {
                    WakeWordVoiceService.setIntentionallyPaused(false)
                }
            }
            if (!bypassPauseForManualMic && isPausedOrHaltedForRestart()) {
                restoreSystemStreamAfterStartChime()
                isRecognizerSessionActive = false
                _isListening.value = false
                restartJob?.cancel()
                restartJob = null
                pendingRestartReason = null
                WakeWordVoiceService.cancelCoordinatorSpeechSession(
                    reason = "ready_for_speech_while_paused",
                    destroyInstance = false
                )
                recordTrace(
                    "CB_ON_READY_FOR_SPEECH_ABORTED_PAUSED",
                    "paused=$isIntentionallyPaused manualStop=${manualStopLatched.get()} asleep=$isAsleep suspended=${isHandsFreeSuspendedForStopSendOrTts}"
                )
                return
            }
            // Restore STREAM_SYSTEM as soon as the recognizer is ready so normal system sounds work
            restoreSystemStreamAfterStartChime()
            consecutiveTransientErrors = 0
            isWaitingForFocusRecovery = false
            hasActiveLivenessCycle = true
            sawNonZeroRmsInCurrentCycle = false
            _isListening.value = true
            AudioStateMediator.updateMicOwner(
                if (isInChatDictationMode) VoiceMicOwner.DICTATING else VoiceMicOwner.COORDINATOR_PASSIVE
            )
            if (isInChatDictationMode || computeCurrentSpeechLoopUiState() == SpeechLoopUiState.DICTATING) {
                val hadPendingWakeHandoff = hasPendingWakeHandoffSettle
                clearWakeHandoffLatch(reason = "on_ready_for_speech_dictating")
                if (hadPendingWakeHandoff) {
                    recordTrace(
                        "WAKE_TO_DICTATION_HANDOFF_CANCELLED",
                        "reason=on_ready_for_speech_dictating loopState=DICTATING",
                        warnIfOffMain = true
                    )
                }
                armDictationSilencePromptTimer(resetStartTime = false)
                armOrResetMidSpeechStallWatchdog("on_ready_for_speech")
            }
            recordTrace("CB_ON_READY_FOR_SPEECH", "recognizer ready for speech", warnIfOffMain = true)
            onReadyStateChanged(
                true,
                if (isInChatDictationMode) {
                    "Dictating into chat composer..."
                } else {
                    "Listening for wake word (SpeechRecognizer)..."
                }
            )
        }

        override fun onBeginningOfSpeech() {
            if (!isSessionTokenActiveForCallbacks()) return
            // User started speaking — reset idle timeout counter and trigger barge-in if TTS is playing
            consecutiveIdleTimeouts = 0
            _isListening.value = true
            com.example.profile.AcousticProfileVaultManager.onImmediateSpeechBargeInDetected("sr_beginning_of_speech")
            if (isInChatDictationMode) {
                markPostWakeSpeechActivity()
                lastDictationSpeechActivityEpochMs = clockMs()
                dictationSilenceTimerJob?.cancel()
                dictationSilenceTimerJob = null
                resetDictationSilenceActivityOnSpeechOrInput(rearmTimer = true)
                armOrResetMidSpeechStallWatchdog("on_beginning_of_speech")
            }
            recordTrace("CB_ON_BEGINNING_OF_SPEECH", "speech onset detected", warnIfOffMain = true)
            onBargeInSpeechDetected()
            onStatusMessage("Detecting speech...")
        }

        override fun onRmsChanged(rmsdB: Float) {
            if (!isSessionTokenActiveForCallbacks()) return
            val normalizedRms = rmsdB.coerceIn(0f, 10f)
            hasActiveLivenessCycle = true
            if (normalizedRms > 0f) {
                sawNonZeroRmsInCurrentCycle = true
                consecutiveZeroRmsCycles = 0
            }
            val noiseOffsetDb = runCatching { ambientNoiseFloorOffsetDbProvider() }.getOrDefault(0f)
            val gatedRms = if (noiseOffsetDb > 0f && !isActiveVadSpeechAboveNoiseFloor(normalizedRms)) {
                0f
            } else {
                normalizedRms
            }
            if (isInChatDictationMode && gatedRms > 0f) {
                lastDictationSpeechActivityEpochMs = clockMs()
            }
            com.example.profile.AcousticProfileVaultManager.onSingletonRmsSample(
                rawRmsOrDbfs = gatedRms,
                isDbfsInput = false,
                nowMs = clockMs(),
                isTtsOrDictationBusy = isInChatDictationMode || isExternalGuardBlocked(),
                context = appContext
            )
            pushRmsSample(gatedRms)
            onRmsChangedCallback(gatedRms)
        }

        override fun onBufferReceived(buffer: ByteArray?) {
            if (!isSessionTokenActiveForCallbacks()) return
            if (buffer != null && buffer.isNotEmpty()) {
                onAudioBufferReceived(buffer)
            }
        }

        override fun onEndOfSpeech() {
            if (!isSessionTokenActiveForCallbacks()) return
            // CRITICAL: Never call startListening() inside onEndOfSpeech().
            // Wait for onResults() or onError() so we never enter a rapid restart loop.
            lastEndOfSpeechEpochMs = clockMs()
            _isListening.value = false
            _liveRmsDb.value = 0f
            if (isInChatDictationMode) {
                armOrResetMidSpeechStallWatchdog("on_end_of_speech")
            }
            recordTrace("CB_ON_END_OF_SPEECH", "speech ended; awaiting onResults/onError", warnIfOffMain = true)
        }

        override fun onError(error: Int) {
            if (!isSessionTokenActiveForCallbacks()) {
                restoreSystemStreamAfterStartChime()
                return
            }
            val stateAtError = computeCurrentSpeechLoopUiState()
            trailingSilenceDebounceJob?.cancel()
            trailingSilenceDebounceJob = null
            isRecognizerSessionActive = false
            _isListening.value = false
            _liveRmsDb.value = 0f
            restoreSystemStreamAfterStartChime()
            val errorLabel = errorCodeToString(error)
            com.example.util.VoiceDiagnosticLogManager.logEvent(
                appContext,
                errorLabel,
                "errorCode=$error state=${stateAtError.label} dictating=$isInChatDictationMode"
            )
            Timber.tag(TAG).w(
                "onError(%s) | state=%s dictating=%b idleTimeouts=%d transientErrors=%d rateLimitStatus=%s",
                errorLabel,
                stateAtError.label,
                isInChatDictationMode,
                consecutiveIdleTimeouts,
                consecutiveTransientErrors,
                lastRateLimitBypassStatusInternal
            )
            recordTrace(
                "CB_ON_ERROR",
                "error=$errorLabel idleTimeouts=$consecutiveIdleTimeouts transientErrors=$consecutiveTransientErrors",
                warnIfOffMain = true
            )

            if (isTransientAudioFocusLoss && error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                cancelProcessingWatchdog(reason = "error_transient_audiofocus_loss")
                isProcessing = false
                if (isInChatDictationMode) {
                    setInChatDictationMode(false)
                }
                isWaitingForFocusRecovery = true
                WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                refreshMutexSnapshotFlow()
                Timber.tag(TAG).d(
                    "onError(%s) skipped: transient audio focus loss active (reset processing=false, extSrActive=false)",
                    errorLabel
                )
                recordTrace(
                    "CB_ON_ERROR_TRANSIENT_AUDIOFOCUS_LOSS_SKIP",
                    "error=$errorLabel isTransientAudioFocusLoss=true processing=false extSrActive=false -> waiting for focus gain"
                )
                return
            }

            when (error) {
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    consecutiveTransientErrors++
                    recordTrace("CB_ON_ERROR_RECOGNIZER_BUSY", "error=$errorLabel -> soft cancel() + 400ms backoff retry")
                    if (!shouldAbortListening()) {
                        runCatching { onNonSilenceRecognitionError(error, errorLabel, isInChatDictationMode) }
                    }
                    WakeWordVoiceService.cancelCoordinatorSpeechSession(
                        reason = "error_recognizer_busy",
                        destroyInstance = false
                    )
                    val passiveOrContinuousActive = isContinuousModeEnabled() || isPassiveWakeListeningEnabled() || isPassiveWakeSessionActive || isInChatDictationMode
                    if (!shouldAbortListening() && passiveOrContinuousActive && consecutiveTransientErrors <= maxTransientErrorRestarts) {
                        scheduleDebouncedRestart(delayMs = 400L, reason = "error_recognizer_busy_backoff", enforceMinDebounce = false)
                    }
                }

                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    if (hasRecordAudioPermission()) {
                        Timber.tag(TAG).w(
                            "onError(ERROR_INSUFFICIENT_PERMISSIONS): OS permission is granted; treating as false-positive audio/TTS contention"
                        )
                        recordTrace(
                            "CB_ON_ERROR_FALSE_POSITIVE_INSUFFICIENT_PERMISSIONS_IGNORED",
                            "OS RECORD_AUDIO permission is granted; treating ERROR_INSUFFICIENT_PERMISSIONS(9) as transient audio/TTS contention"
                        )
                        onPrepareHardwareBeforeStart()
                        val passiveOrContinuousActive = isContinuousModeEnabled() || isPassiveWakeListeningEnabled() || isPassiveWakeSessionActive
                        if (!isTransientAudioFocusLoss &&
                            !isTransientFocusLoss &&
                            !shouldAbortListening() &&
                            passiveOrContinuousActive
                        ) {
                            scheduleDebouncedRestart(delayMs = DEFAULT_RESTART_DEBOUNCE_MS)
                        }
                        return
                    }
                    isIntentionallyPaused = true
                    restartJob?.cancel()
                    restartJob = null
                    VoiceCrashlyticsMonitor.setVoiceCustomKey("last_sr_error", errorLabel)
                    VoiceCrashlyticsMonitor.recordVoiceAnomaly(
                        component = "SpeechRecognitionCoordinator",
                        operation = "onError.INSUFFICIENT_PERMISSIONS",
                        reason = "SpeechRecognizer reported ERROR_INSUFFICIENT_PERMISSIONS(9) with RECORD_AUDIO ungranted",
                        metadata = mapOf("loop_state" to stateAtError.name)
                    )
                    onInsufficientPermissions()
                    runCatching { onNonSilenceRecognitionError(error, errorLabel, isInChatDictationMode) }
                    onReadyStateChanged(
                        false,
                        "Microphone permission required for wake-word listening"
                    )
                }

                SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                SpeechRecognizer.ERROR_NO_MATCH -> {
                    // 1. Clear any competing pending restart tokens first so handlers cannot collide.
                    restartJob?.cancel()
                    restartJob = null
                    pendingRestartReason = null

                    // 2. Reset idleTimeouts and transientErrors counters so they do not hit an arbitrary max-retry limit
                    consecutiveIdleTimeouts = 0
                    consecutiveTransientErrors = 0

                    var triggeredZeroRmsWatchdog = false
                    if (hasActiveLivenessCycle) {
                        hasActiveLivenessCycle = false
                        val sawAcousticRms = sawNonZeroRmsInCurrentCycle
                        sawNonZeroRmsInCurrentCycle = false
                        if (!sawAcousticRms) {
                            consecutiveZeroRmsCycles++
                            if (consecutiveZeroRmsCycles >= ACOUSTIC_LIVENESS_ZERO_RMS_MAX_CYCLES) {
                                consecutiveZeroRmsCycles = 0
                                acousticLivenessWatchdogResetCount++
                                triggeredZeroRmsWatchdog = true
                                runCatching { audioManager?.mode = AudioManager.MODE_NORMAL }
                                if (preferBuiltInMicProvider()) {
                                    AudioRouteMonitor.lockAudioManagerToBuiltInMicIfPreferred(appContext, preferBuiltInMic = true)
                                }
                                resetRecognizerInstanceInternal()
                                recordTrace(
                                    "ACOUSTIC_LIVENESS_WATCHDOG_RESET",
                                    "error=$errorLabel zeroRmsCycles=$ACOUSTIC_LIVENESS_ZERO_RMS_MAX_CYCLES mode=MODE_NORMAL resetCount=$acousticLivenessWatchdogResetCount recreations=$recognizerRecreationCount",
                                    warnIfOffMain = true
                                )
                            }
                        } else {
                            consecutiveZeroRmsCycles = 0
                        }
                    } else {
                        sawNonZeroRmsInCurrentCycle = false
                    }

                    val wasDictating = isInChatDictationMode
                    val bufferedPartials = lastPartialCandidates
                    lastPartialCandidates = emptyList()

                    if (isPausedOrHaltedForRestart()) {
                        restartJob?.cancel()
                        restartJob = null
                        pendingRestartReason = null
                        WakeWordVoiceService.cancelScheduledServiceSpeechRestarts("error_no_match_paused")
                        if (wasDictating) {
                            setInChatDictationMode(false, forceClearWakeLatch = true)
                        }
                        recordTrace(
                            "CB_ON_ERROR_PAUSED_RESTART_ABORTED",
                            "error=$errorLabel paused=$isIntentionallyPaused manualStop=${manualStopLatched.get()} asleep=$isAsleep suspended=${isHandsFreeSuspendedForStopSendOrTts}"
                        )
                        return
                    }

                    Timber.tag(TAG).d(
                        "onError(%s) silence rollover | wasDictating=%b bufferedPartials=%d zeroRmsCycles=%d -> resetting counters (idle=0, transient=0) & bypassing rate-limiter (150ms)",
                        errorLabel,
                        wasDictating,
                        bufferedPartials.size,
                        consecutiveZeroRmsCycles
                    )

                    if (wasDictating) {
                        val customWakeWordsForPartial = runCatching { activeWakeWordsProvider() }.getOrDefault(emptyList())
                        val cleanBufferedPartial = bufferedPartials.firstOrNull()?.let { raw ->
                            val (hadWake, stripped) = extractWakeTriggeredTranscript(raw, customWakeWordsForPartial)
                            if (hadWake) stripped.trim() else raw.trim()
                        }.orEmpty()
                        val configuredSilenceThresholdMs = clampRuntimeDictationSilenceThresholdMs(
                            runCatching { dictationSilenceThresholdMsProvider() }
                                .getOrDefault(0L)
                                .coerceAtLeast(0L)
                        )
                        if (isManualHoldActive &&
                            !isAsleep &&
                            !isIntentionallyPaused &&
                            !isTransientFocusLoss &&
                            !isTransientAudioFocusLoss
                        ) {
                            dictationInPlaceTransitionAtMs = 0L
                            dictationSilenceTimerJob?.cancel()
                            dictationSilenceTimerJob = null
                            if (cleanBufferedPartial.isNotEmpty()) {
                                appendDictationSegment(cleanBufferedPartial)
                                val combinedPreview = buildCombinedDictationTranscript()
                                if (combinedPreview.isNotBlank()) {
                                    val routedTarget = _activeAudioRouteTarget.value
                                    if (routedTarget != AudioRouteTarget.MAIN_CHAT && routedPartialCallback != null) {
                                        runCatching { routedPartialCallback?.invoke(routedTarget, combinedPreview) }
                                    } else {
                                        runCatching { onPartialTranscripts(listOf(combinedPreview)) }
                                    }
                                }
                            }
                            cancelProcessingWatchdog()
                            isProcessing = false
                            isTurnProcessingLocked = false
                            recordTrace(
                                "DICTATION_MANUAL_HOLD_SILENCE_ROLLOVER",
                                "error=$errorLabel isManualHoldActive=true safeDelayMs=0 combinedLen=${buildCombinedDictationTranscript().length}"
                            )
                            if (!shouldAbortListening()) {
                                scheduleRestart(
                                    delayMs = 0L,
                                    reason = REASON_SILENCE_TIMEOUT_LOOP
                                )
                            }
                            return
                        }
                        if (configuredSilenceThresholdMs > 0L &&
                            !isAsleep &&
                            !isIntentionallyPaused &&
                            !isTransientFocusLoss &&
                            !isTransientAudioFocusLoss
                        ) {
                            dictationInPlaceTransitionAtMs = 0L
                            dictationSilenceTimerJob?.cancel()
                            dictationSilenceTimerJob = null
                            if (cleanBufferedPartial.isNotEmpty()) {
                                appendDictationSegment(cleanBufferedPartial)
                                val combinedPreview = buildCombinedDictationTranscript()
                                if (combinedPreview.isNotBlank()) {
                                    val routedTarget = _activeAudioRouteTarget.value
                                    if (routedTarget != AudioRouteTarget.MAIN_CHAT && routedPartialCallback != null) {
                                        runCatching { routedPartialCallback?.invoke(routedTarget, combinedPreview) }
                                    } else {
                                        runCatching { onPartialTranscripts(listOf(combinedPreview)) }
                                    }
                                }
                            }
                            armDictationSilencePromptTimer(resetStartTime = false)
                            cancelProcessingWatchdog()
                            isProcessing = false
                            isTurnProcessingLocked = false
                            val hasPriorSpeechInTurn = lastDictationSpeechActivityEpochMs > 0L ||
                                cleanBufferedPartial.isNotEmpty() ||
                                synchronized(accumulatedDictationSegments) { accumulatedDictationSegments.isNotEmpty() }
                            if (hasPriorSpeechInTurn) {
                                recordTrace(
                                    "DICTATION_SOFT_PAUSE_ROLLOVER",
                                    "error=$errorLabel thresholdMs=$configuredSilenceThresholdMs combinedLen=${buildCombinedDictationTranscript().length}"
                                )
                            }
                            recordTrace(
                                "DICTATION_SILENCE_KEEP_LISTENING_ROLLOVER",
                                "error=$errorLabel thresholdMs=$configuredSilenceThresholdMs promptActive=${_isDictationSilencePromptActive.value} combinedLen=${buildCombinedDictationTranscript().length}"
                            )
                            if (!shouldAbortListening()) {
                                scheduleRestart(
                                    delayMs = SILENCE_TIMEOUT_ROLLOVER_DELAY_MS,
                                    reason = REASON_SILENCE_TIMEOUT_LOOP
                                )
                            }
                            return
                        }

                        val hasAccumulatedSegments = synchronized(accumulatedDictationSegments) {
                            accumulatedDictationSegments.isNotEmpty()
                        }
                        val inheritedSessionExpiredBeforeSpeech = dictationInPlaceTransitionAtMs > 0L &&
                            cleanBufferedPartial.isEmpty() &&
                            !hasAccumulatedSegments &&
                            (clockMs() - dictationInPlaceTransitionAtMs) <= 5000L
                        dictationInPlaceTransitionAtMs = 0L
                        if (inheritedSessionExpiredBeforeSpeech &&
                            !isAsleep &&
                            !isIntentionallyPaused &&
                            !isTransientFocusLoss &&
                            !isTransientAudioFocusLoss
                        ) {
                            recordTrace(
                                "DICTATION_INHERITED_SILENCE_ROLLOVER",
                                "error=$errorLabel rolling over inherited passive session into fresh dictation window"
                            )
                            scheduleRestart(delayMs = SILENCE_TIMEOUT_ROLLOVER_DELAY_MS, reason = REASON_SILENCE_TIMEOUT_LOOP)
                            return
                        }

                        if (cleanBufferedPartial.isNotEmpty()) {
                            appendDictationSegment(cleanBufferedPartial)
                        }
                        val combinedDictation = buildCombinedDictationTranscript()
                        val effectiveSilenceFinalizeMs = resolveEffectiveDictationSilenceFinalizeMs()
                        val elapsedSilenceMs = if (lastDictationSpeechActivityEpochMs > 0L) {
                            (clockMs() - lastDictationSpeechActivityEpochMs).coerceAtLeast(0L)
                        } else {
                            effectiveSilenceFinalizeMs
                        }
                        if (hasAccumulatedSegments &&
                            elapsedSilenceMs < effectiveSilenceFinalizeMs &&
                            !isAsleep &&
                            !isIntentionallyPaused &&
                            !isTransientFocusLoss &&
                            !isTransientAudioFocusLoss
                        ) {
                            val remainingSilenceMs = resolveEffectiveDictationSilenceFinalizeMs(
                                (effectiveSilenceFinalizeMs - elapsedSilenceMs).coerceAtLeast(MIN_PARTIAL_SILENCE_FINALIZE_MS)
                            )
                            recordTrace(
                                "DICTATION_MID_SENTENCE_PAUSE_CONTINUE",
                                "error=$errorLabel elapsedSilenceMs=$elapsedSilenceMs remainingMs=$remainingSilenceMs combinedLen=${combinedDictation.length}"
                            )
                            if (!isManualHoldActive) {
                                scheduleDictationTrueSilenceFinalize(remainingSilenceMs)
                            }
                            scheduleRestart(
                                delayMs = SILENCE_TIMEOUT_ROLLOVER_DELAY_MS,
                                reason = REASON_DICTATION_PHRASE_CONTINUATION
                            )
                            return
                        }

                        // If post-wake active listening timeout expired without any speech spoken, revert cleanly to idle.
                        if (_isPostWakeListeningTimeoutActive.value &&
                            combinedDictation.isEmpty() &&
                            !sawSpeechDuringPostWakeSession &&
                            activePostWakeSessionStartedAtMs > 0L
                        ) {
                            val timeoutMs = runCatching { postWakeListeningTimeoutMsProvider() }
                                .getOrDefault(com.example.util.AppSettingsManager.DEFAULT_POST_WAKE_LISTENING_TIMEOUT_SEC * 1000L)
                                .coerceIn(
                                    com.example.util.AppSettingsManager.MIN_POST_WAKE_LISTENING_TIMEOUT_SEC * 1000L,
                                    com.example.util.AppSettingsManager.MAX_POST_WAKE_LISTENING_TIMEOUT_SEC * 1000L
                                )
                            if ((clockMs() - activePostWakeSessionStartedAtMs).coerceAtLeast(0L) >= timeoutMs) {
                                revertPostWakeListeningSessionToIdle(reason = "error_timeout_post_wake_expired_${timeoutMs}ms")
                                return
                            }
                        }

                        // If Hands-Free Chat continuous listening is active and no utterance was spoken yet,
                        // stay in active Chat dictation mode and immediately roll over into a fresh listening window!
                        if (combinedDictation.isEmpty() &&
                            shouldKeepContinuousChatDictation() &&
                            _activeAudioRouteTarget.value == AudioRouteTarget.MAIN_CHAT &&
                            !isAsleep &&
                            !isIntentionallyPaused &&
                            !isTransientFocusLoss &&
                            !isTransientAudioFocusLoss
                        ) {
                            dictationSilenceTimerJob?.cancel()
                            dictationSilenceTimerJob = null
                            lastDictationSpeechActivityEpochMs = 0L
                            cancelProcessingWatchdog()
                            isProcessing = false
                            recordTrace(
                                "CONTINUOUS_CHAT_HANDS_FREE_SILENCE_REARM",
                                "error=$errorLabel keeping isInChatDictationMode=true and re-arming active Chat listening"
                            )
                            if (!shouldAbortListening()) {
                                scheduleRestart(
                                    delayMs = SILENCE_TIMEOUT_ROLLOVER_DELAY_MS,
                                    reason = REASON_SILENCE_TIMEOUT_LOOP
                                )
                            }
                            return
                        }

                        // If a 1.5s non-auditory navigation gate is active, never flush or clear the
                        // dictation buffer on silence timeout; keep listening cleanly for cancel/confirm.
                        if (AudioStateMediator.isNonAuditoryNavigationGateLocked()) {
                            recordTrace(
                                "DICTATION_SILENCE_ERROR_PRESERVED_FOR_GATE",
                                "error=$errorLabel segments=${getAccumulatedDictationSegments().size}"
                            )
                            if (!shouldAbortListening() && !isAsleep && !isIntentionallyPaused) {
                                scheduleRestart(
                                    delayMs = SILENCE_TIMEOUT_ROLLOVER_DELAY_MS,
                                    reason = REASON_SILENCE_TIMEOUT_LOOP
                                )
                            }
                            return
                        }

                        // Exit dictation once the full silence window completes and automatically submit the combined message if non-empty
                        dictationSilenceTimerJob?.cancel()
                        dictationSilenceTimerJob = null
                        synchronized(accumulatedDictationSegments) {
                            accumulatedDictationSegments.clear()
                        }
                        lastDictationSpeechActivityEpochMs = 0L
                        val routedTarget = _activeAudioRouteTarget.value
                        val routedCb = routedFinalCallback
                        setInChatDictationMode(false, forceClearWakeLatch = true)
                        if (combinedDictation.isNotEmpty()) {
                            if (routedTarget != AudioRouteTarget.MAIN_CHAT && routedCb != null) {
                                runCatching { routedCb.invoke(routedTarget, combinedDictation) }
                            } else {
                                runCatching { onFinalTranscripts(listOf(combinedDictation)) }
                            }
                        }
                        cancelProcessingWatchdog()
                        isProcessing = false
                    } else if (bufferedPartials.isNotEmpty()) {
                        // If we captured a valid partial transcript with a wake word before timeout, finalize it now
                        val customWakeWords = activeWakeWordsProvider()
                        val extracted = extractMatchedWakeWordAndPrompt(bufferedPartials.first(), customWakeWords)
                        if (extracted != null && extracted.second.isNotBlank()) {
                            val dispatched = onOneBreathWakeQueryFinalized(extracted.first, extracted.second)
                            if (!dispatched) {
                                onFinalTranscripts(bufferedPartials)
                            }
                        }
                    }

                    val passiveOrHandsFree = isContinuousModeEnabled() ||
                        isPassiveWakeListeningEnabled() ||
                        isHandsFreeMode ||
                        isPassiveWakeSessionActive
                    val coordinatorWillAutoRollover = passiveOrHandsFree &&
                        !isAsleep &&
                        !isIntentionallyPaused &&
                        !isTransientFocusLoss &&
                        !isTransientAudioFocusLoss &&
                        autoStartOnWindowFocus &&
                        !shouldAbortListening()

                    // Never fire SERVICE_RESUMED_AFTER_UI_MIC / external re-arm from passive wake ambient silence
                    // or while the coordinator itself is queuing its own 150ms rollover.
                    if (wasDictating && !coordinatorWillAutoRollover) {
                        onSilenceTimeoutDuringVoiceTurn()
                    }

                    // 2. Graceful Rollover: In Android, ERROR_NO_MATCH (7) and ERROR_SPEECH_TIMEOUT (6) are
                    //    standard silence callbacks, not fatal errors. Do not abort with CB_ON_ERROR_RESTART_ABORTED.
                    //    In passive wake mode on ERROR_NO_MATCH, perform a lightweight cancel() before the 150ms restart.
                    if (passiveOrHandsFree && !isAsleep && !isIntentionallyPaused && !isTransientFocusLoss && !isTransientAudioFocusLoss) {
                        if (wasDictating) {
                            cancelProcessingWatchdog()
                            isProcessing = false
                        }
                        if (!autoStartOnWindowFocus && !isInChatDictationMode) {
                            startPassivePcmSpotterMonitoring(reason = "silence_timeout_pcm_spotter_handoff")
                        } else if (!shouldAbortListening()) {
                            if (!wasDictating && !triggeredZeroRmsWatchdog && error == SpeechRecognizer.ERROR_NO_MATCH) {
                                WakeWordVoiceService.cancelCoordinatorSpeechSession(
                                    reason = "error_no_match_lightweight",
                                    destroyInstance = false
                                )
                            }
                            scheduleRestart(delayMs = SILENCE_TIMEOUT_ROLLOVER_DELAY_MS, reason = REASON_SILENCE_TIMEOUT_LOOP)
                        }
                    } else if (!passiveOrHandsFree && !isInChatDictationMode) {
                        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                        refreshMutexSnapshotFlow()
                    }
                }

                SpeechRecognizer.ERROR_CLIENT,
                11 -> {
                    val wasDictating = isInChatDictationMode
                    val extSrActiveAtError = WakeWordVoiceService.isExternalSpeechRecognizerActive.value
                    val suppressContentionOrPausedSpikes = isIntentionallyPaused || extSrActiveAtError

                    if (isPausedOrHaltedForRestart()) {
                        lastEndOfSpeechEpochMs = 0L
                        lastPartialCandidates = emptyList()
                        restartJob?.cancel()
                        restartJob = null
                        pendingRestartReason = null
                        wakeHandoffSettleJob?.cancel()
                        wakeHandoffSettleJob = null
                        WakeWordVoiceService.cancelScheduledServiceSpeechRestarts("error_client_paused")
                        WakeWordVoiceService.cancelCoordinatorSpeechSession(
                            reason = "error_client_paused",
                            destroyInstance = false
                        )
                        if (wasDictating) {
                            setInChatDictationMode(false, forceClearWakeLatch = true)
                        }
                        refreshMutexSnapshotFlow()
                        recordTrace(
                            "CB_ON_ERROR_IGNORED_CONTENTION_OR_PAUSED",
                            "error=$errorLabel isIntentionallyPaused=$isIntentionallyPaused manualStop=${manualStopLatched.get()} suspended=$isHandsFreeSuspendedForStopSendOrTts wasDictating=$wasDictating extSrActive=$extSrActiveAtError totalErrors=${_errorCount.value} recreations=$recognizerRecreationCount"
                        )
                        return
                    }

                    if (isProcessing && (isTurnProcessingLocked || isExternalGuardBlocked() || !wasDictating) &&
                        isWindowFocused && hasActiveWindowFocus() && !isTransientFocusLoss
                    ) {
                        lastEndOfSpeechEpochMs = 0L
                        lastPartialCandidates = emptyList()
                        WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
                        refreshMutexSnapshotFlow()
                        Timber.tag(TAG).d(
                            "onError(%s): suppressed active-turn state clear during teardown (isProcessing=true lock=%b extGuard=%b wasDictating=%b)",
                            errorLabel,
                            isTurnProcessingLocked,
                            isExternalGuardBlocked(),
                            wasDictating
                        )
                        if (suppressContentionOrPausedSpikes) {
                            recordTrace(
                                "CB_ON_ERROR_IGNORED_CONTENTION_OR_PAUSED",
                                "error=$errorLabel during_processing=true extSrActive=$extSrActiveAtError totalErrors=${_errorCount.value} recreations=$recognizerRecreationCount"
                            )
                        }
                        recordTrace(
                            "CB_ON_ERROR_CLIENT_DURING_PROCESSING_SUPPRESSED",
                            "isProcessing=true lockForActiveTurn=$isTurnProcessingLocked extGuard=${isExternalGuardBlocked()} wasDictating=$wasDictating -> deferring to turn completion finally block"
                        )
                        return
                    }

                    val elapsedSinceEndOfSpeech = if (lastEndOfSpeechEpochMs > 0L) {
                        clockMs() - lastEndOfSpeechEpochMs
                    } else {
                        Long.MAX_VALUE
                    }
                    val rightAfterEndOfSpeech = elapsedSinceEndOfSpeech in 0L..5000L
                    lastEndOfSpeechEpochMs = 0L

                    if (wasDictating || rightAfterEndOfSpeech) {
                        val bufferedPartials = lastPartialCandidates
                        lastPartialCandidates = emptyList()
                        val combinedStaged = buildCombinedDictationTranscript(
                            bufferedPartials.firstOrNull { it.isNotBlank() }?.trim()
                        )
                        clearAccumulatedDictationState()
                        cancelProcessingWatchdog(reason = "error_client_dictation_recovery")
                        isProcessing = false
                        isTurnProcessingLocked = false
                        if (combinedStaged.isNotEmpty()) {
                            runCatching { onDictationErrorClientPartialStaged(combinedStaged) }
                        }
                        if (suppressContentionOrPausedSpikes) {
                            recordTrace(
                                "CB_ON_ERROR_IGNORED_CONTENTION_OR_PAUSED",
                                "error=$errorLabel wasDictating=$wasDictating stagedLen=${combinedStaged.length} totalErrors=${_errorCount.value} recreations=$recognizerRecreationCount"
                            )
                        }

                        val isInitialWakeHandoffClientError = wasDictating &&
                            !rightAfterEndOfSpeech &&
                            combinedStaged.isEmpty() &&
                            lastWakeHandoffDictationStartAtMs > 0L &&
                            (clockMs() - lastWakeHandoffDictationStartAtMs) in 0L..3000L
                        val canRetryContinuousChatDictation = wasDictating &&
                            (shouldKeepContinuousChatDictation() || isManualHoldActive || isInitialWakeHandoffClientError) &&
                            !isAsleep &&
                            !isIntentionallyPaused &&
                            !isTransientFocusLoss &&
                            !isTransientAudioFocusLoss &&
                            rapidRecreationWindowCount < MAX_RAPID_RECOGNIZER_RECREATIONS

                        if (canRetryContinuousChatDictation) {
                            lastWakeHandoffDictationStartAtMs = 0L
                            setInChatDictationMode(true)
                            WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
                            WakeWordVoiceService.setExternalSpeechRecognizerActive(true, cancelPendingCoordinatorTimers = false)
                            if (suppressContentionOrPausedSpikes) {
                                WakeWordVoiceService.cancelCoordinatorSpeechSession(
                                    reason = "error_client_dictation_retry_cancel",
                                    destroyInstance = false
                                )
                            } else {
                                resetRecognizerInstanceInternal()
                            }
                            refreshMutexSnapshotFlow()
                            val retryDelayMs = com.example.util.AppSettingsManager
                                .getVoiceResponseDelayMs(appContext)
                                .coerceAtLeast(WAKE_TO_DICTATION_SETTLE_DELAY_MS)
                            Timber.tag(TAG).w(
                                "onError(%s): continuous Hands-Free Chat / wake dictation self-heal | stagedLen=%d -> keeping dictating=true & retrying in %dms (spikeSuppressed=%b)",
                                errorLabel,
                                combinedStaged.length,
                                retryDelayMs,
                                suppressContentionOrPausedSpikes
                            )
                            recordTrace(
                                "CB_ON_ERROR_CLIENT_DICTATION_RECREATE_RETRY",
                                "wasDictating=true continuousChat=${shouldKeepContinuousChatDictation()} stagedLen=${combinedStaged.length} retryDelayMs=$retryDelayMs spikeSuppressed=$suppressContentionOrPausedSpikes"
                            )
                            restartJob?.cancel()
                            pendingRestartReason = "error_client_dictation_recreate_retry"
                            wakeHandoffSettleJob?.cancel()
                            wakeHandoffSettleJob = null
                            restartJob = scope.launch(mainDispatcher) {
                                delay(retryDelayMs)
                                pendingRestartReason = null
                                if (isInChatDictationMode &&
                                    !isPausedOrHaltedForRestart() &&
                                    !isTransientFocusLoss &&
                                    !isTransientAudioFocusLoss &&
                                    !shouldAbortListening() &&
                                    !_isListening.value
                                ) {
                                    lastStartAttemptEpochMs = 0L
                                    startListening(
                                        userInitiated = false,
                                        bypassRateLimit = true,
                                        reason = "error_client_dictation_recreate_retry"
                                    )
                                }
                            }
                            return
                        }

                        setInChatDictationMode(false, forceClearWakeLatch = true)
                        if (suppressContentionOrPausedSpikes) {
                            WakeWordVoiceService.cancelCoordinatorSpeechSession(
                                reason = "error_client_dictation_cooldown_cancel",
                                destroyInstance = false
                            )
                        } else {
                            resetRecognizerInstanceInternal()
                        }
                        if (WakeWordVoiceService.isUiDictationHandoffActive) {
                            refreshMutexSnapshotFlow()
                            return
                        }
                        WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
                        refreshMutexSnapshotFlow()
                        Timber.tag(TAG).w(
                            "onError(%s): dictation/post-onEndOfSpeech recovery | wasDictating=%b rightAfterEndOfSpeech=%b stagedLen=%d -> reset processing=false, dictating=false, scheduling 500ms handoff (spikeSuppressed=%b)",
                            errorLabel,
                            wasDictating,
                            rightAfterEndOfSpeech,
                            combinedStaged.length,
                            suppressContentionOrPausedSpikes
                        )
                        recordTrace(
                            "CB_ON_ERROR_CLIENT_DICTATION_RECOVERY",
                            "wasDictating=$wasDictating rightAfterEndOfSpeech=$rightAfterEndOfSpeech stagedLen=${combinedStaged.length} processing=false dictating=false cooldownMs=$ERROR_CLIENT_DICTATION_COOLDOWN_MS"
                        )
                        restartJob?.cancel()
                        pendingRestartReason = "error_client_dictation_cooldown_restart"
                        restartJob = scope.launch(mainDispatcher) {
                            delay(ERROR_CLIENT_DICTATION_COOLDOWN_MS)
                            pendingRestartReason = null
                            val passiveOrHandsFree = isContinuousModeEnabled() ||
                                isPassiveWakeListeningEnabled() ||
                                isHandsFreeMode ||
                                isPassiveWakeSessionActive
                            if (passiveOrHandsFree && !isAsleep && !isIntentionallyPaused) {
                                isProcessing = false
                                if (!autoStartOnWindowFocus && !isInChatDictationMode) {
                                    startPassivePcmSpotterMonitoring(reason = "error_client_dictation_cooldown_pcm_handoff")
                                } else if (!shouldAbortListening()) {
                                    startListening(
                                        userInitiated = false,
                                        bypassRateLimit = true,
                                        reason = "error_client_dictation_cooldown_restart"
                                    )
                                }
                            } else {
                                if (!WakeWordVoiceService.isUiDictationHandoffActive) {
                                    WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
                                }
                                refreshMutexSnapshotFlow()
                            }
                        }
                        return
                    }

                    val passiveOrContinuousActive = isContinuousModeEnabled() || isPassiveWakeListeningEnabled() || isPassiveWakeSessionActive
                    if (isTransientFocusLoss) {
                        cancelProcessingWatchdog(reason = "error_client_transient_focus_hard_kill")
                        isProcessing = false
                        if (isInChatDictationMode) {
                            setInChatDictationMode(false)
                        }
                        isWaitingForFocusRecovery = passiveOrContinuousActive && !isAsleep
                        if (!WakeWordVoiceService.isUiDictationHandoffActive) {
                            WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
                        }
                        refreshMutexSnapshotFlow()
                        Timber.tag(TAG).d("onError(%s): transient focus loss hard-kill -> reset processing=false & waiting for focus", errorLabel)
                        recordTrace(
                            "CB_ON_ERROR_CLIENT_TRANSIENT_FOCUS_HARD_KILL",
                            "isTransientFocusLoss=true processing=false extSrActive=${WakeWordVoiceService.isExternalSpeechRecognizerActive.value} loopState=${computeCurrentSpeechLoopUiState().name} -> skipping immediate recreation"
                        )
                        if (passiveOrContinuousActive && !isAsleep && !WakeWordVoiceService.isUiDictationHandoffActive) {
                            scheduleSingleBoundedTransientFocusRecovery(reason = "error_client_transient_focus_hard_kill")
                        }
                        return
                    }

                    val needsTransientFocusSkip = passiveOrContinuousActive &&
                        !isAsleep &&
                        !WakeWordVoiceService.isUiDictationHandoffActive &&
                        !(isWindowFocused && hasActiveWindowFocus() && !isTransientAudioFocusLoss && !isExternalGuardBlocked())

                    if (extSrActiveAtError && (!needsTransientFocusSkip || error == 11)) {
                        cancelProcessingWatchdog(reason = "error_ignored_ext_sr_active")
                        isProcessing = false
                        if (!WakeWordVoiceService.isUiDictationHandoffActive && !isInChatDictationMode && !passiveOrContinuousActive) {
                            WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
                        }
                        refreshMutexSnapshotFlow()
                        recordTrace(
                            "CB_ON_ERROR_IGNORED_CONTENTION_OR_PAUSED",
                            "error=$errorLabel isIntentionallyPaused=$isIntentionallyPaused extSrActive=$extSrActiveAtError uiHandoff=${WakeWordVoiceService.isUiDictationHandoffActive} totalErrors=${_errorCount.value} recreations=$recognizerRecreationCount"
                        )
                        return
                    }

                    if (error == 11) {
                        // Non-paused, non-extSrActive ERROR_UNKNOWN(11): fall through to standard transient backoff
                        consecutiveTransientErrors++
                        _errorCount.update { it + 1 }
                        VoiceCrashlyticsMonitor.setVoiceCustomKey("last_sr_error", errorLabel)
                        VoiceCrashlyticsMonitor.recordVoiceAnomaly(
                            component = "SpeechRecognitionCoordinator",
                            operation = "onError.$errorLabel",
                            reason = "SpeechRecognizer non-silence error $errorLabel (attempt $consecutiveTransientErrors/$maxTransientErrorRestarts)",
                            metadata = mapOf(
                                "loop_state" to stateAtError.name,
                                "dictating" to isInChatDictationMode.toString(),
                                "transient_attempt" to consecutiveTransientErrors.toString()
                            )
                        )
                        if (!shouldAbortListening()) {
                            runCatching { onNonSilenceRecognitionError(error, errorLabel, wasDictating) }
                        }
                        if (!shouldAbortListening() && passiveOrContinuousActive && consecutiveTransientErrors <= maxTransientErrorRestarts) {
                            val backoffMs = (MIN_RESTART_DEBOUNCE_MS * consecutiveTransientErrors)
                                .coerceAtLeast(MIN_RESTART_DEBOUNCE_MS)
                                .coerceAtMost(4500L)
                            scheduleDebouncedRestart(delayMs = backoffMs)
                        }
                        return
                    }

                    if (passiveOrContinuousActive && !isPausedOrHaltedForRestart()) {
                        isIntentionallyPaused = false
                        consecutiveTransientErrors = 0
                        // Never leave LoopState stranded in PROCESSING when ERROR_CLIENT(5) terminates SpeechRecognizer
                        cancelProcessingWatchdog(reason = "error_client_hands_free_reset")
                        isProcessing = false
                        if (isWindowFocused && hasActiveWindowFocus() && !isTransientAudioFocusLoss && !isExternalGuardBlocked()) {
                            isWaitingForFocusRecovery = false
                            resetRecognizerInstanceInternal()
                            Timber.tag(TAG).w("onError(ERROR_CLIENT): recreated SpeechRecognizer and scheduling debounced restart")
                            recordTrace(
                                "CB_ON_ERROR_CLIENT_TRANSIENT_RESET",
                                "handsFree=true cleared isIntentionallyPaused & isProcessing=false and recreated recognizer"
                            )
                            scheduleDebouncedRestart(delayMs = DEFAULT_RESTART_DEBOUNCE_MS)
                        } else {
                            if (isInChatDictationMode) {
                                setInChatDictationMode(false)
                            }
                            isWaitingForFocusRecovery = true
                            WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
                            refreshMutexSnapshotFlow()
                            recordTrace(
                                "CB_ON_ERROR_CLIENT_TRANSIENT_FOCUS_SKIP",
                                "handsFree=true skipped immediate recognizer recreation during focus/guard contention; reset processing=false extSrActive=false loopState=${computeCurrentSpeechLoopUiState().name}"
                            )
                            scheduleSingleBoundedTransientFocusRecovery(reason = "error_client_transient_focus_skip")
                        }
                    } else {
                        cancelProcessingWatchdog(reason = "error_client_aborted")
                        isProcessing = false
                        isWaitingForFocusRecovery = false
                        WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
                        refreshMutexSnapshotFlow()
                        recordTrace("CB_ON_ERROR_CLIENT_ABORTED", "client stop while handsFree=false or asleep (processing=false extSrActive=false)")
                    }
                }

                else -> {
                    if (isTransientFocusLoss) {
                        recordTrace(
                            "CB_ON_ERROR_TRANSIENT_FOCUS_HARD_KILL",
                            "error=$errorLabel isTransientFocusLoss=true -> returning immediately"
                        )
                        return
                    }
                    consecutiveTransientErrors++
                    _errorCount.update { it + 1 }
                    VoiceCrashlyticsMonitor.setVoiceCustomKey("last_sr_error", errorLabel)
                    VoiceCrashlyticsMonitor.recordVoiceAnomaly(
                        component = "SpeechRecognitionCoordinator",
                        operation = "onError.$errorLabel",
                        reason = "SpeechRecognizer non-silence error $errorLabel (attempt $consecutiveTransientErrors/$maxTransientErrorRestarts)",
                        metadata = mapOf(
                            "loop_state" to stateAtError.name,
                            "dictating" to isInChatDictationMode.toString(),
                            "transient_attempt" to consecutiveTransientErrors.toString()
                        )
                    )

                    val wasDictatingOnError = isInChatDictationMode
                    if (!shouldAbortListening()) {
                        runCatching { onNonSilenceRecognitionError(error, errorLabel, wasDictatingOnError) }
                    }
                    val passiveOrContinuousActive = isContinuousModeEnabled() || isPassiveWakeListeningEnabled() || isPassiveWakeSessionActive
                    val canRetryAudioOrTransient = passiveOrContinuousActive || (error == SpeechRecognizer.ERROR_AUDIO && wasDictatingOnError)

                    if (error == SpeechRecognizer.ERROR_AUDIO) {
                        // Recreate recognizer instance on ERROR_AUDIO(3) so Bluetooth SCO / headset mic route changes bind cleanly
                        resetRecognizerInstanceInternal()
                        recordTrace(
                            "CB_ON_ERROR_AUDIO_ROUTE_RECOVERY",
                            "error=$errorLabel transientErrors=$consecutiveTransientErrors wasDictating=$wasDictatingOnError passive=$passiveOrContinuousActive"
                        )
                    }

                    if (shouldAbortListening() || !canRetryAudioOrTransient) {
                        if (wasDictatingOnError) {
                            setInChatDictationMode(false)
                        }
                        if (!passiveOrContinuousActive) {
                            WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                        }
                        refreshMutexSnapshotFlow()
                        Timber.tag(TAG).w(
                            "onError(%s) transient restart aborted | shouldAbort=%b passiveOrContinuous=%b extSrActive=%b",
                            errorLabel,
                            shouldAbortListening(),
                            passiveOrContinuousActive,
                            WakeWordVoiceService.isExternalSpeechRecognizerActive.value
                        )
                        recordTrace(
                            "CB_ON_ERROR_TRANSIENT_ABORTED",
                            "error=$errorLabel guard blocked transient restart extSrActive=${WakeWordVoiceService.isExternalSpeechRecognizerActive.value}"
                        )
                        return
                    }

                    if (consecutiveTransientErrors <= maxTransientErrorRestarts) {
                        val backoffMs = if (error == SpeechRecognizer.ERROR_AUDIO) {
                            BLUETOOTH_ROUTE_SETTLE_DELAY_MS
                        } else {
                            (MIN_RESTART_DEBOUNCE_MS * consecutiveTransientErrors)
                                .coerceAtLeast(MIN_RESTART_DEBOUNCE_MS)
                                .coerceAtMost(4500L)
                        }
                        Timber.tag(TAG).w(
                            "onError(%s) scheduling transient backoff restart in %dms (attempt %d/%d)",
                            errorLabel,
                            backoffMs,
                            consecutiveTransientErrors,
                            maxTransientErrorRestarts
                        )
                        if (error == SpeechRecognizer.ERROR_AUDIO) {
                            scheduleRestart(delayMs = backoffMs, reason = "error_audio_bluetooth_recovery")
                        } else {
                            scheduleDebouncedRestart(delayMs = backoffMs)
                        }
                    } else {
                        val keepContinuousChat = wasDictatingOnError && shouldKeepContinuousChatDictation()
                        val coordinatorOwnsForeground = autoStartOnWindowFocus && (
                            keepContinuousChat ||
                                isContinuousModeEnabled() ||
                                isPassiveWakeListeningEnabled() ||
                                isPassiveWakeSessionActive
                            )
                        val extSrGuarded = WakeWordVoiceService.isExternalSpeechRecognizerActive.value &&
                            (keepContinuousChat || coordinatorOwnsForeground)
                        if (extSrGuarded || coordinatorOwnsForeground) {
                            consecutiveTransientErrors = 0
                            resetRecognizerInstanceInternal()
                            if (!keepContinuousChat && wasDictatingOnError) {
                                setInChatDictationMode(false)
                            }
                            recordTrace(
                                "CB_ON_ERROR_FALLBACK_TO_PCM_GUARDED_COORDINATOR_ACTIVE",
                                "error=$errorLabel extSrActive=${WakeWordVoiceService.isExternalSpeechRecognizerActive.value} keepContinuousChat=$keepContinuousChat -> staying on SpeechRecognitionCoordinator without starting raw PCM"
                            )
                            scheduleDebouncedRestart(
                                delayMs = MIN_RESTART_DEBOUNCE_MS,
                                reason = "coordinator_guarded_recovery"
                            )
                        } else {
                            // Switch cleanly to silent hardware AudioRecord PCM fallback only if MainActivity has window focus and Coordinator does not own foreground SR
                            if (wasDictatingOnError) {
                                setInChatDictationMode(false)
                            }
                            stopListening(markIntentionallyPaused = !passiveOrContinuousActive)
                            if (!passiveOrContinuousActive) {
                                WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                            }
                            if (isWindowFocused && hasActiveWindowFocus()) {
                                Timber.tag(TAG).w(
                                    "onError(%s) max transient retries reached (%d) -> falling back to PCM",
                                    errorLabel,
                                    consecutiveTransientErrors
                                )
                                recordTrace(
                                    "CB_ON_ERROR_FALLBACK_TO_PCM",
                                    "error=$errorLabel transientErrors=$consecutiveTransientErrors"
                                )
                                onFallbackToPcmRequested()
                            } else {
                                recordTrace(
                                    "CB_ON_ERROR_FALLBACK_TO_PCM_SKIPPED_NO_WINDOW_FOCUS",
                                    "error=$errorLabel skipped AudioRecord.startRecording() because MainActivity lacks window focus"
                                )
                            }
                        }
                    }
                }
            }
        }

        override fun onResults(results: Bundle?) {
            if (!isSessionTokenActiveForCallbacks()) {
                restoreSystemStreamAfterStartChime()
                return
            }
            trailingSilenceDebounceJob?.cancel()
            trailingSilenceDebounceJob = null
            speechBoundary250msJob?.cancel()
            speechBoundary250msJob = null
            lastEndOfSpeechEpochMs = 0L
            lastPartialCandidates = emptyList()
            isRecognizerSessionActive = false
            hasActiveLivenessCycle = false
            sawNonZeroRmsInCurrentCycle = false
            consecutiveZeroRmsCycles = 0
            _isListening.value = false
            _liveRmsDb.value = 0f
            restoreSystemStreamAfterStartChime()
            consecutiveIdleTimeouts = 0
            consecutiveTransientErrors = 0
            isDispatchingOnResults = true

            try {
                val rawMatches = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.map { it.trim() }
                    ?.filter { it.isNotBlank() && !com.example.data.model.ChatMessage.isLegacyAudioPlaceholder(it) }
                    .orEmpty()

                val primarySpokenText = rawMatches.firstOrNull().orEmpty()
                val matches = if (primarySpokenText.isNotBlank()) {
                    listOf(primarySpokenText) + rawMatches.drop(1)
                } else {
                    emptyList()
                }

                recordTrace(
                    "CB_ON_RESULTS",
                    "matchesCount=${matches.size} primary=\"${primarySpokenText.take(60)}\"",
                    warnIfOffMain = true
                )

                var handledTerminalAction = false
                val wasDictating = isInChatDictationMode
                val isDuplicateOfPartialFinalize = matches.isNotEmpty() &&
                    lastPartialFinalizedText.isNotBlank() &&
                    (clockMs() - lastPartialFinalizedAtMs) in 0L..1500L &&
                    matches.first().equals(lastPartialFinalizedText, ignoreCase = true)
                if (isDuplicateOfPartialFinalize) {
                    lastPartialFinalizedText = ""
                    lastPartialFinalizedAtMs = 0L
                    recordTrace(
                        "CB_ON_RESULTS_DEDUPED_AFTER_PARTIAL_FINALIZE",
                        "skipped duplicate final dispatch for \"${matches.first().take(60)}\""
                    )
                    handledTerminalAction = true
                } else if (matches.isNotEmpty()) {
                    if (wasDictating) {
                        val customWakeWords = runCatching { activeWakeWordsProvider() }.getOrDefault(emptyList())
                        val (hadWakePrefix, strippedDictationText) = extractWakeTriggeredTranscript(matches.first(), customWakeWords)
                        val effectiveDictationSegment = if (hadWakePrefix) strippedDictationText.trim() else matches.first().trim()
                        val configuredSilenceThresholdMs = clampRuntimeDictationSilenceThresholdMs(
                            runCatching { dictationSilenceThresholdMsProvider() }
                                .getOrDefault(0L)
                                .coerceAtLeast(0L)
                        )
                        markPostWakeSpeechActivity()
                        lastDictationSpeechActivityEpochMs = clockMs()
                        resetDictationSilenceActivityOnSpeechOrInput(rearmTimer = true)
                        armOrResetMidSpeechStallWatchdog("on_results_dictation")

                        val isSpokenSend = AudioCommandSanitizer.containsSendTrigger(effectiveDictationSegment)
                        if (isSpokenSend) {
                            val sanitized = AudioCommandSanitizer.sanitizeSpokenText(effectiveDictationSegment, wakeWords = customWakeWords)
                            if (sanitized.isNotBlank()) {
                                appendDictationSegment(sanitized)
                            }
                            handledTerminalAction = finalizeAccumulatedDictation(reason = "dictation_spoken_send")
                        } else if (hadWakePrefix && effectiveDictationSegment.isBlank()) {
                            recordTrace(
                                "DICTATION_WAKE_PREFIX_STRIPPED_KEEP_LISTENING",
                                "bare wake phrase spoken while already dictating; keeping mic open"
                            )
                            if (!isAsleep && !isIntentionallyPaused && !isTransientFocusLoss && !isTransientAudioFocusLoss) {
                                scheduleRestart(
                                    delayMs = SILENCE_TIMEOUT_ROLLOVER_DELAY_MS,
                                    reason = REASON_DICTATION_PHRASE_CONTINUATION
                                )
                            }
                            handledTerminalAction = true
                        } else {
                            val gateOrKeywordHandled = runCatching {
                                onKeywordBoundaryTranscript(
                                    listOf(effectiveDictationSegment),
                                    true,
                                    TranscriptStabilizationSource.FINAL_PACKET
                                )
                            }.getOrDefault(false)
                            if (gateOrKeywordHandled) {
                                if (AudioStateMediator.isNonAuditoryNavigationGateLocked()) {
                                    pauseDictationFinalizeTimersForGate()
                                }
                                if (isInChatDictationMode &&
                                    !isAsleep &&
                                    !isIntentionallyPaused &&
                                    !isTransientFocusLoss &&
                                    !isTransientAudioFocusLoss
                                ) {
                                    scheduleRestart(
                                        delayMs = if (isManualHoldActive) 0L else SILENCE_TIMEOUT_ROLLOVER_DELAY_MS,
                                        reason = REASON_DICTATION_PHRASE_CONTINUATION
                                    )
                                }
                                handledTerminalAction = true
                            } else {
                                // Do not cut off mid-sentence on early recognizer pause: append this spoken phrase
                                // into the rolling dictation buffer, update live preview, and re-arm SpeechRecognizer.
                                appendDictationSegment(effectiveDictationSegment)
                                val combinedSoFar = buildCombinedDictationTranscript()
                                if (combinedSoFar.isNotBlank()) {
                                    val routedTarget = _activeAudioRouteTarget.value
                                    if (routedTarget != AudioRouteTarget.MAIN_CHAT && routedPartialCallback != null) {
                                        runCatching { routedPartialCallback?.invoke(routedTarget, combinedSoFar) }
                                    } else {
                                        runCatching { onPartialTranscripts(listOf(combinedSoFar)) }
                                    }
                                }
                                recordTrace(
                                    "DICTATION_PHRASE_APPENDED",
                                    "segments=${getAccumulatedDictationSegments().size} combinedLen=${combinedSoFar.length} silenceThresholdMs=$configuredSilenceThresholdMs"
                                )
                                if (!isManualHoldActive && configuredSilenceThresholdMs > 0L) {
                                    val effectiveSilenceFinalizeMs = resolveEffectiveDictationSilenceFinalizeMs()
                                    val elapsedSilenceMs = if (lastDictationSpeechActivityEpochMs > 0L) {
                                        (clockMs() - lastDictationSpeechActivityEpochMs).coerceAtLeast(0L)
                                    } else {
                                        0L
                                    }
                                    val remainingSilenceMs = (effectiveSilenceFinalizeMs - elapsedSilenceMs).coerceAtLeast(100L)
                                    scheduleDictationTrueSilenceFinalize(remainingSilenceMs)
                                }
                                if (!isAsleep && !isIntentionallyPaused && !isTransientFocusLoss && !isTransientAudioFocusLoss) {
                                    scheduleRestart(
                                        delayMs = if (isManualHoldActive) 0L else SILENCE_TIMEOUT_ROLLOVER_DELAY_MS,
                                        reason = REASON_DICTATION_PHRASE_CONTINUATION
                                    )
                                }
                                handledTerminalAction = true
                            }
                        }
                    } else {
                        val gateIntercepted = if (AudioStateMediator.isNonAuditoryNavigationGateLocked()) {
                            runCatching {
                                onKeywordBoundaryTranscript(
                                    matches,
                                    false,
                                    TranscriptStabilizationSource.FINAL_PACKET
                                )
                            }.getOrDefault(false)
                        } else {
                            false
                        }
                        if (gateIntercepted) {
                            handledTerminalAction = true
                        } else {
                            val customWakeWords = runCatching { activeWakeWordsProvider() }.getOrDefault(emptyList())
                            val extracted = extractMatchedWakeWordAndPrompt(matches.first(), customWakeWords)
                            if (extracted != null && extracted.second.isNotBlank()) {
                                handledTerminalAction = runCatching {
                                    onOneBreathWakeQueryFinalized(extracted.first, extracted.second)
                                }.getOrDefault(false)
                            }
                            if (!handledTerminalAction) {
                                handledTerminalAction = runCatching { onFinalTranscripts(matches) }.getOrDefault(false)
                            }
                        }
                    }
                } else if (wasDictating) {
                    val configuredSilenceThresholdMs = clampRuntimeDictationSilenceThresholdMs(
                        runCatching { dictationSilenceThresholdMsProvider() }
                            .getOrDefault(0L)
                            .coerceAtLeast(0L)
                    )
                    val hasAccumulated = synchronized(accumulatedDictationSegments) {
                        accumulatedDictationSegments.isNotEmpty()
                    }
                    if ((isManualHoldActive || configuredSilenceThresholdMs > 0L) &&
                        !isAsleep &&
                        !isIntentionallyPaused &&
                        !isTransientFocusLoss &&
                        !isTransientAudioFocusLoss
                    ) {
                        if (!isManualHoldActive) {
                            armDictationSilencePromptTimer(resetStartTime = false)
                        }
                        scheduleRestart(
                            delayMs = if (isManualHoldActive) 0L else SILENCE_TIMEOUT_ROLLOVER_DELAY_MS,
                            reason = REASON_SILENCE_TIMEOUT_LOOP
                        )
                        handledTerminalAction = true
                    } else if (!hasAccumulated) {
                        setInChatDictationMode(false, forceClearWakeLatch = true)
                    }
                }

                if (isInChatDictationMode || hasPendingWakeHandoffSettle) {
                    handledTerminalAction = true
                }

                val isDictationContinuing = isInChatDictationMode &&
                    pendingRestartReason == REASON_DICTATION_PHRASE_CONTINUATION &&
                    !shouldAbortListening()
                if ((handledTerminalAction && !isDictationContinuing) || shouldAbortListening()) {
                    restartJob?.cancel()
                    restartJob = null
                    val nextSessionId = nextGlobalSessionId()
                    if (boundListenerSessionId >= 0L &&
                        !manualStopLatched.get() &&
                        !isIntentionallyPaused &&
                        !isDestroyedInstance
                    ) {
                        boundListenerSessionId = nextSessionId
                    }
                    dictationSilenceTimerJob?.cancel()
                    dictationSilenceTimerJob = null
                    trailingSilenceDebounceJob?.cancel()
                    trailingSilenceDebounceJob = null
                }

                recordTrace(
                    "CB_ON_RESULTS_POST_DISPATCH",
                    "handledTerminalAction=$handledTerminalAction shouldAbort=${shouldAbortListening()}"
                )

                // Only schedule a debounced restart (>= 1500ms) if continuous or passive wake listening is still active
                // and we are not paused, asleep, or busy processing a command or settling wake-to-dictation handoff.
                val passiveOrContinuousActive = isContinuousModeEnabled() || isPassiveWakeListeningEnabled() || isPassiveWakeSessionActive
                if (!handledTerminalAction && !shouldAbortListening() && passiveOrContinuousActive) {
                    if (!autoStartOnWindowFocus && !isInChatDictationMode) {
                        startPassivePcmSpotterMonitoring(reason = "on_results_pcm_spotter_handoff")
                    } else {
                        scheduleDebouncedRestart(delayMs = DEFAULT_RESTART_DEBOUNCE_MS)
                    }
                } else if (!passiveOrContinuousActive && !isInChatDictationMode && !hasPendingWakeHandoffSettle) {
                    WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                    refreshMutexSnapshotFlow()
                }
            } finally {
                lastOnResultsCompletedAtMs = clockMs()
                isDispatchingOnResults = false
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!isSessionTokenActiveForCallbacks()) return
            val matches = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.map { it.trim() }
                ?.filter { it.isNotBlank() }
                .orEmpty()
            if (matches.isNotEmpty()) {
                consecutiveIdleTimeouts = 0
                val customWakeWords = runCatching { activeWakeWordsProvider() }.getOrDefault(emptyList())
                val effectiveMatches = if (isInChatDictationMode) {
                    markPostWakeSpeechActivity()
                    lastDictationSpeechActivityEpochMs = clockMs()
                    dictationSilenceTimerJob?.cancel()
                    dictationSilenceTimerJob = null
                    resetDictationSilenceActivityOnSpeechOrInput(rearmTimer = true)
                    armOrResetMidSpeechStallWatchdog("on_partial_results")
                    val (hadWakePrefix, strippedPartial) = extractWakeTriggeredTranscript(matches.first(), customWakeWords)
                    if (hadWakePrefix && strippedPartial.isBlank()) {
                        lastPartialCandidates = emptyList()
                        recordTrace(
                            "DICTATION_WAKE_PREFIX_STRIPPED_KEEP_LISTENING",
                            "partial wake phrase stripped while already dictating"
                        )
                        if (isTtsOrStreamingPlaying()) {
                            onBargeInSpeechDetected()
                        }
                        return
                    }
                    val cleanPrimary = if (hadWakePrefix) strippedPartial.trim() else matches.first()
                    listOf(cleanPrimary) + matches.drop(1)
                } else {
                    matches
                }
                lastPartialCandidates = effectiveMatches
                val combinedPreviewMatches = if (isInChatDictationMode) {
                    val combinedPrimary = buildCombinedDictationTranscript(effectiveMatches.first())
                    listOf(combinedPrimary) + effectiveMatches.drop(1)
                } else {
                    effectiveMatches
                }
                recordTrace(
                    "CB_ON_PARTIAL_RESULTS",
                    "partial=\"${combinedPreviewMatches.first().take(60)}\"",
                    warnIfOffMain = true
                )
                if (isTtsOrStreamingPlaying()) {
                    onBargeInSpeechDetected()
                }
                val routedTarget = _activeAudioRouteTarget.value
                if (routedTarget != AudioRouteTarget.MAIN_CHAT && routedPartialCallback != null) {
                    runCatching { routedPartialCallback?.invoke(routedTarget, combinedPreviewMatches.first()) }
                } else {
                    runCatching { onPartialTranscripts(combinedPreviewMatches) }
                }

                // Trailing silence debounce for one-breath wake-word + prompt execution or legacy auto-finalize dictation
                val hasCompoundPrefix = !isInChatDictationMode &&
                    hasPendingCompoundWakePrefix(effectiveMatches.first(), customWakeWords)
                val extracted = if (isInChatDictationMode || hasCompoundPrefix) {
                    null
                } else {
                    extractMatchedWakeWordAndPrompt(effectiveMatches.first(), customWakeWords)
                }
                val configuredSilenceThresholdMs = clampRuntimeDictationSilenceThresholdMs(
                    runCatching { dictationSilenceThresholdMsProvider() }
                        .getOrDefault(0L)
                        .coerceAtLeast(0L)
                )
                val shouldDebounceInChatDictation = false
                val effectivePartialDebounceMs = if (isInChatDictationMode) {
                    resolveEffectiveDictationSilenceFinalizeMs()
                } else {
                    TRAILING_SILENCE_DEBOUNCE_MS.coerceAtLeast(MIN_PARTIAL_SILENCE_FINALIZE_MS)
                }
                trailingSilenceDebounceJob?.cancel()
                val expectedPartialSessionId = activeSessionId.get()
                if (!isManualHoldActive && !hasCompoundPrefix && ((extracted != null && extracted.second.length >= 3) || shouldDebounceInChatDictation)) {
                    trailingSilenceDebounceJob = scope.launch(mainDispatcher) {
                        delay(effectivePartialDebounceMs)
                        if (isManualHoldActive || !isSessionTokenActiveForCallbacks(expectedPartialSessionId)) {
                            return@launch
                        }
                        val pending = lastPartialCandidates
                        val hasAccumulated = synchronized(accumulatedDictationSegments) {
                            accumulatedDictationSegments.isNotEmpty()
                        }
                        if ((pending.isNotEmpty() || hasAccumulated) && (_isListening.value || isInChatDictationMode)) {
                            val wasDictatingNow = isInChatDictationMode
                            if (wasDictatingNow) {
                                finalizeAccumulatedDictation(reason = "partial_silence_debounce_${effectivePartialDebounceMs}ms")
                            } else if (pending.isNotEmpty()) {
                                lastPartialCandidates = emptyList()
                                lastPartialFinalizedText = pending.first().trim()
                                lastPartialFinalizedAtMs = clockMs()
                                recordTrace(
                                    "PARTIAL_SILENCE_FINALIZE",
                                    "finalizing partial=\"${pending.first().take(60)}\""
                                )
                                WakeWordVoiceService.stopListeningOnlyCoordinatorSpeechSession(
                                    reason = "partial_silence_finalize"
                                )
                                val latestExtracted = extractMatchedWakeWordAndPrompt(pending.first(), customWakeWords)
                                if (latestExtracted != null && latestExtracted.second.isNotBlank()) {
                                    val dispatched = runCatching {
                                        onOneBreathWakeQueryFinalized(
                                            latestExtracted.first,
                                            latestExtracted.second
                                        )
                                    }.getOrDefault(false)
                                    if (!dispatched) {
                                        runCatching { onFinalTranscripts(pending) }
                                    }
                                } else {
                                    runCatching { onFinalTranscripts(pending) }
                                }
                            }
                        }
                    }
                }
                // 250ms speech-boundary stabilizer for KeywordDictionaryEngine + UtteranceShapeFilter:
                // Ignores speculative partial transcripts until a 250ms silence pause stabilizes the segment.
                speechBoundary250msJob?.cancel()
                val boundarySessionId = activeSessionId.get()
                val wasDictatingOnBoundary = isInChatDictationMode
                val boundaryCandidates = effectiveMatches
                if (boundaryCandidates.firstOrNull()?.isNotBlank() == true) {
                    speechBoundary250msJob = scope.launch(mainDispatcher) {
                        delay(UtteranceShapeFilter.SPEECH_BOUNDARY_PAUSE_MS)
                        if (!isSessionTokenActiveForCallbacks(boundarySessionId)) {
                            return@launch
                        }
                        val handledBoundary = runCatching {
                            onKeywordBoundaryTranscript(
                                boundaryCandidates,
                                wasDictatingOnBoundary,
                                TranscriptStabilizationSource.SILENCE_BOUNDARY_250MS
                            )
                        }.getOrDefault(false)
                        if (handledBoundary) {
                            lastPartialCandidates = emptyList()
                            trailingSilenceDebounceJob?.cancel()
                            trailingSilenceDebounceJob = null
                            if (AudioStateMediator.isNonAuditoryNavigationGateLocked()) {
                                pauseDictationFinalizeTimersForGate()
                            }
                        }
                    }
                }
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {
            recordTrace("CB_ON_EVENT", "eventType=$eventType", warnIfOffMain = true)
        }
    }
}
