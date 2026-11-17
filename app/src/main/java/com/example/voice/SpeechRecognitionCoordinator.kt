package com.example.voice

import android.content.Context
import android.content.Intent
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    private val onDiagnosticTrace: (stage: String, details: String) -> Unit = { _, _ -> }
) {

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
        fun hasPendingCompoundWakePrefix(
            rawTranscript: String,
            customWakeWords: Collection<String> = emptyList()
        ): Boolean {
            val normTranscript = rawTranscript.trim()
                .lowercase(java.util.Locale.ROOT)
                .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
            if (normTranscript.isBlank()) return false
            val normCandidates = customWakeWords
                .asSequence()
                .map {
                    it.trim().lowercase(java.util.Locale.ROOT)
                        .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
                        .replace(Regex("""\s+"""), " ")
                        .trim()
                }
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

    private var speechRecognizer: SpeechRecognizer? = null
    private var restartJob: Job? = null
    private var windowFocusDebounceJob: Job? = null
    private var unmuteWatchdogJob: Job? = null
    private var trailingSilenceDebounceJob: Job? = null
    private var dictationSilenceTimerJob: Job? = null
    private var processingWatchdogJob: Job? = null
    private var transientFocusRecoveryJob: Job? = null
    private var wakeHandoffSettleJob: Job? = null
    private var dictationSilencePromptJob: Job? = null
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
     * Enables or disables explicit manual hold / floating-window manual override (`isManualHoldActive`).
     * While `true`, disables the dictation continuation segment cap completely and forces
     * `bypassRateLimit = true` (`safeDelayMs = 0L`) so continuous dictation never stalls or cuts off.
     */
    fun setManualHoldActive(active: Boolean, reason: String = "manual_hold_state_change") {
        val changed = isManualHoldActive != active || _isManualHoldActiveFlow.value != active
        isManualHoldActive = active
        _isManualHoldActiveFlow.value = active
        if (active) {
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

    private fun armDictationSilencePromptTimer(resetStartTime: Boolean) {
        val thresholdMs = runCatching { dictationSilenceThresholdMsProvider() }.getOrDefault(0L).coerceAtLeast(0L)
        if (!isInChatDictationMode || isAsleep || isProcessing || isIntentionallyPaused || thresholdMs <= 0L) {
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
        dictationSilencePromptJob = scope.launch(mainDispatcher) {
            delay(remainingMs)
            val latestThresholdMs = runCatching { dictationSilenceThresholdMsProvider() }.getOrDefault(0L).coerceAtLeast(0L)
            if (isInChatDictationMode &&
                !isAsleep &&
                !isProcessing &&
                !isIntentionallyPaused &&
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
        if (rearmTimer && isInChatDictationMode && !isAsleep && !isProcessing && !isIntentionallyPaused) {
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
            lastDictationSpeechActivityEpochMs = clockMs()
            resetDictationSilenceActivityOnSpeechOrInput(rearmTimer = true)
        }
    }

    fun refreshDictationSilenceThresholdConfig() {
        if (isInChatDictationMode && !isAsleep && !isProcessing) {
            val thresholdMs = runCatching { dictationSilenceThresholdMsProvider() }.getOrDefault(0L).coerceAtLeast(0L)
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
        val configuredMs = runCatching { dictationSilenceThresholdMsProvider() }
            .getOrDefault(0L)
            .coerceAtLeast(0L)
        val baseThresholdMs = if (configuredMs > 0L) {
            configuredMs.coerceAtLeast(MIN_PARTIAL_SILENCE_FINALIZE_MS)
        } else {
            DICTATION_TRUE_SILENCE_TIMEOUT_MS.coerceAtLeast(MIN_PARTIAL_SILENCE_FINALIZE_MS)
        }
        return maxOf(requestedTimeoutMs, baseThresholdMs, MIN_PARTIAL_SILENCE_FINALIZE_MS)
    }

    private fun scheduleDictationTrueSilenceFinalize(timeoutMs: Long = resolveEffectiveDictationSilenceFinalizeMs()) {
        dictationSilenceTimerJob?.cancel()
        if (isManualHoldActive) {
            dictationSilenceTimerJob = null
            return
        }
        val safeTimeoutMs = resolveEffectiveDictationSilenceFinalizeMs(timeoutMs)
        dictationSilenceTimerJob = scope.launch(mainDispatcher) {
            delay(safeTimeoutMs)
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
        try {
            speechRecognizer?.stopListening()
        } catch (_: Exception) {
        }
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
        get() = restartJob?.isActive == true || wakeHandoffSettleJob?.isActive == true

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
        get() = speechRecognizer != null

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
        return when {
            isProcessing -> SpeechLoopUiState.PROCESSING
            isInChatDictationMode -> SpeechLoopUiState.DICTATING
            isWaitingForFocusRecovery -> SpeechLoopUiState.PAUSED_OR_IDLE
            !isAsleep && !isIntentionallyPaused && (
                _isListening.value ||
                    hasPendingRestart ||
                    isContinuousModeEnabled() ||
                    isPassiveWakeListeningEnabled() ||
                    isPassiveWakeSessionActive
                ) -> SpeechLoopUiState.PASSIVE_LISTENING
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

    private fun refreshMutexSnapshotFlow() {
        val windowFocusedNow = isWindowFocused && hasActiveWindowFocus()
        val currentLoopState = computeCurrentSpeechLoopUiState()
        syncServicePipelineGuardState(currentLoopState)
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
        _debugHudState.value = CoordinatorDebugHudState(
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
            recentTransitions = transitionsSnapshot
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
        val ringBufferEntries = synchronized(logBufferLock) {
            recentTransitionsRingBuffer.toList()
        }
        val hud = CoordinatorDebugHudState(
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
            recentTransitions = ringBufferEntries
        )
        return buildString {
            appendLine("=== SpeechRecognition Debug HUD ===")
            appendLine("Loop State: ${hud.loopState.label} (${hud.loopState.name})")
            appendLine("Last Stage: ${hud.lastTransitionStage}")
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
            restartJob?.cancel()
            restartJob = null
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
        if (isInChatDictationMode && paused) {
            isIntentionallyPaused = false
            isInputFocusPaused = false
            recordTrace("SET_INTENTIONALLY_PAUSED_IGNORED_DICTATING", "paused=$paused ignored while isInChatDictationMode=true")
            return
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
            "StateTransition [setProcessingState]: %s -> %s (processing=%b)",
            previousState.label,
            nextState.label,
            processing
        )
        recordTrace("SET_PROCESSING_STATE", "processing=$processing prev=${previousState.name} next=${nextState.name}")
        refreshMutexSnapshotFlow()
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

        recordTrace(
            "AUDIO_ROUTE_HANDOFF",
            "reason=$reason wasListening=$wasListening wasDictating=$wasDictating passiveOrContinuous=$passiveOrContinuousActive"
        )

        if (!wasListening && !wasDictating && !passiveOrContinuousActive) {
            if (!isProcessing) {
                WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
            }
            refreshMutexSnapshotFlow()
            return
        }

        _isListening.value = false
        _liveRmsDb.value = 0f
        resetRecognizerInstanceInternal()

        val canRestartOnNewRoute = (wasDictating || passiveOrContinuousActive) &&
            !isAsleep &&
            !isIntentionallyPaused &&
            !isProcessing &&
            isWindowFocused &&
            hasActiveWindowFocus()

        if (canRestartOnNewRoute) {
            if (wasDictating) {
                setInChatDictationMode(true)
            }
            WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
            scheduleRestart(
                delayMs = BLUETOOTH_ROUTE_SETTLE_DELAY_MS,
                reason = "bluetooth_route_handoff:$reason"
            )
        } else {
            if (wasDictating) {
                setInChatDictationMode(false)
            }
            WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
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
            isIntentionallyPaused = false
            isInputFocusPaused = false
            consecutiveIdleTimeouts = 0
            consecutiveTransientErrors = 0
            WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
        } else {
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
     * Starts live in-chat voice dictation via [SpeechRecognizer].
     * Transitions from `PASSIVE_LISTENING` to `DICTATING` without calling [destroy] or rebuilding
     * the [SpeechRecognizer] instance unless a non-recoverable error explicitly demands it.
     */
    fun startDictation(userInitiated: Boolean = true): Boolean {
        WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
        WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
        if (userInitiated) {
            clearWakeHandoffLatch(reason = "user_initiated_dictation")
            isAsleep = false
            lastStartAttemptEpochMs = 0L
            consecutiveIdleTimeouts = 0
            consecutiveTransientErrors = 0
            consecutiveDictationContinuationBypasses = 0
        }
        isWaitingForFocusRecovery = false
        transientFocusRecoveryJob?.cancel()
        transientFocusRecoveryJob = null
        restartJob?.cancel()
        restartJob = null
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
        if (!userInitiated) {
            lastWakeHandoffDictationStartAtMs = nowAtDictationRequest
        }
        val withinPostResultsUnwindWindow = lastOnResultsCompletedAtMs > 0L &&
            (nowAtDictationRequest - lastOnResultsCompletedAtMs) in 0L until configuredVoiceDelayMs
        val shouldDeferWakeToDictationSettle = !userInitiated && (
            configuredVoiceDelayMs > 0L ||
                isDispatchingOnResults ||
                withinPostResultsUnwindWindow ||
                speechRecognizer != null
            )

        if (shouldDeferWakeToDictationSettle) {
            dictationInPlaceTransitionAtMs = 0L
            _isListening.value = false
            isWakeHandoffLatched = true
            if (wakeHandoffSettleJob?.isActive == true) {
                refreshMutexSnapshotFlow()
                return true
            }
            recordTrace(
                "WAKE_TO_DICTATION_HANDOFF_DEFERRED",
                "settleDelayMs=$configuredVoiceDelayMs isDispatchingOnResults=$isDispatchingOnResults hadRecognizer=${speechRecognizer != null}"
            )
            refreshMutexSnapshotFlow()
            wakeHandoffSettleJob = scope.launch(mainDispatcher) {
                val handoffWaitStartMs = clockMs()
                // Guaranteed to run AFTER onResults() logs CB_ON_RESULTS_POST_DISPATCH and unwinds its stack frame.
                if (speechRecognizer != null) {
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
                    recordTrace(
                        "WAKE_TO_DICTATION_HANDOFF_FIRING",
                        "afterSettleDelayMs=$configuredVoiceDelayMs"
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

        if (_isListening.value && speechRecognizer != null) {
            // Manual Mic Priority Override: cleanly cancel any passive/stale recognizer cycle so we
            // deterministically bind a fresh dictation RecognizerIntent with listening = true.
            isRecognizerSessionActive = false
            _isListening.value = false
            if (isOnMainThread()) {
                runCatching { speechRecognizer?.cancel() }
            }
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
            startDictation(userInitiated = true)
        }
    }

    /**
     * Returns `true` if any window focus, pause, sleep, processing, or permission guard currently
     * blocks starting the [SpeechRecognizer] or `AudioRecord.startRecording()`.
     * Note: `isInputFocusPaused` NEVER blocks dictation (`isInChatDictationMode` or `userInitiated`).
     */
    fun shouldAbortListening(): Boolean {
        if (isInChatDictationMode) {
            isIntentionallyPaused = false
            isInputFocusPaused = false
        }
        val continuousHandsFreeActive = (isContinuousModeEnabled() || isPassiveWakeListeningEnabled() || isPassiveWakeSessionActive) &&
            !isAsleep &&
            !isInChatDictationMode
        if (!continuousHandsFreeActive && !isInChatDictationMode && (!isWindowFocused || !hasActiveWindowFocus())) {
            Log.d(TAG, "Aborting startListening: MainActivity does not have active window focus")
            return true
        }
        if (!isInChatDictationMode && !userInitiated && isInputFocusPaused) {
            Log.d(TAG, "Aborting startListening: isInputFocusPaused=true (passive listening only)")
            return true
        }
        if (isIntentionallyPaused) {
            Log.d(TAG, "Aborting startListening: isIntentionallyPaused=true")
            return true
        }
        if (isAsleep) {
            Log.d(TAG, "Aborting startListening: isAsleep=true")
            return true
        }
        if (isProcessing) {
            Log.d(TAG, "Aborting startListening: isProcessing=true")
            return true
        }
        if (isExternalGuardBlocked()) {
            Log.d(TAG, "Aborting startListening: external guard blocked")
            return true
        }
        if (!hasRecordAudioPermission()) {
            Log.d(TAG, "Aborting startListening: RECORD_AUDIO permission not granted")
            return true
        }
        return false
    }

    /**
     * Builds the [RecognizerIntent] configured with free-form speech model and explicit silence windows:
     * - When [forDictation] is `true` (in-chat dictation): `4500L` possibly complete silence, `6500L` complete silence.
     * - When [forDictation] is `false` (passive wake word): `3000L` possibly complete silence, `5000L` complete silence.
     */
    fun createRecognizerIntent(forDictation: Boolean = isInChatDictationMode): Intent {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        val possiblyCompleteSilenceMs = if (forDictation) {
            DICTATION_POSSIBLY_COMPLETE_SILENCE_LENGTH_MS
        } else {
            3000L
        }
        val completeSilenceMs = if (forDictation) {
            DICTATION_COMPLETE_SILENCE_LENGTH_MS
        } else {
            5000L
        }
        WakeWordManager.configureRecognizerIntent(
            intent = intent,
            callingPackage = appContext.packageName,
            possiblyCompleteSilenceMs = possiblyCompleteSilenceMs,
            completeSilenceMs = completeSilenceMs
        )
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, possiblyCompleteSilenceMs)
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, completeSilenceMs)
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
        val entryState = computeCurrentSpeechLoopUiState()
        this.userInitiated = userInitiated
        restartJob?.cancel()
        restartJob = null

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

        if (!userInitiated && !isInChatDictationMode && (isTransientFocusLoss || isTransientAudioFocusLoss)) {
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

        if (userInitiated || isInChatDictationMode) {
            if (userInitiated) {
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
            consecutiveIdleTimeouts = 0
            consecutiveTransientErrors = 0
        }

        if (shouldAbortListening()) {
            Timber.tag(TAG).w(
                "startListening() aborted by guard | paused=%b asleep=%b processing=%b extGuard=%b hasMicPerm=%b",
                isIntentionallyPaused,
                isAsleep,
                isProcessing,
                isExternalGuardBlocked(),
                hasRecordAudioPermission()
            )
            recordTrace(
                "START_LISTENING_ABORTED",
                "userInitiated=$userInitiated bypassStatus=$lastRateLimitBypassStatusInternal"
            )
            return false
        }

        if (_isListening.value) {
            WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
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
        WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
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
            WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
            onPrepareHardwareBeforeStart()
            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(appContext).apply {
                    setRecognitionListener(recognitionListener)
                }
            }
            isPassiveWakeSessionActive = !isInChatDictationMode
            lastStartAttemptEpochMs = now
            isWaitingForFocusRecovery = false
            transientFocusRecoveryJob?.cancel()
            transientFocusRecoveryJob = null
            muteSystemStreamForStartChime()
            val intent = createRecognizerIntent()
            WakeWordVoiceService.lastSameProcessSpeechRecognizerStartEpochMs = System.currentTimeMillis()
            speechRecognizer?.startListening(intent)
            isRecognizerSessionActive = true
            _isListening.value = true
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
        if (isManualHoldActive) {
            consecutiveDictationContinuationBypasses = 0
            scheduleDebouncedRestart(
                delayMs = 0L,
                reason = reason,
                enforceMinDebounce = false
            )
            return
        }
        if (reason == REASON_DICTATION_PHRASE_CONTINUATION) {
            consecutiveDictationContinuationBypasses++
            if (consecutiveDictationContinuationBypasses > MAX_DICTATION_CONTINUATION_BYPASSES) {
                recordTrace(
                    "DICTATION_CONTINUATION_BYPASS_CAPPED",
                    "count=$consecutiveDictationContinuationBypasses max=$MAX_DICTATION_CONTINUATION_BYPASSES -> enforcing debounce & capping continuation loop"
                )
                if (consecutiveDictationContinuationBypasses > MAX_DICTATION_CONTINUATION_BYPASSES + 2) {
                    finalizeAccumulatedDictation(reason = "dictation_continuation_cap_reached")
                    return
                }
                scheduleDebouncedRestart(
                    delayMs = MIN_RESTART_DEBOUNCE_MS,
                    reason = reason,
                    enforceMinDebounce = true
                )
                return
            }
        }
        val isFastRollover = reason == REASON_SILENCE_TIMEOUT_LOOP ||
            reason == REASON_DICTATION_PHRASE_CONTINUATION ||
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
        restartJob?.cancel()
        restartJob = null

        val passiveOrContinuousActive = isContinuousModeEnabled() ||
            isPassiveWakeListeningEnabled() ||
            isPassiveWakeSessionActive ||
            isInChatDictationMode
        if (isTransientFocusLoss || isTransientAudioFocusLoss || shouldAbortListening() || !passiveOrContinuousActive) {
            recordTrace(
                "SCHEDULE_RESTART_SKIPPED",
                "delayMs=$delayMs reason=${reason ?: "default"} transientLoss=$isTransientFocusLoss transientAudioLoss=$isTransientAudioFocusLoss continuous=$passiveOrContinuousActive"
            )
            return
        }

        val manualHoldBypass = isManualHoldActive
        val isCappedDictationContinuation = !manualHoldBypass &&
            reason == REASON_DICTATION_PHRASE_CONTINUATION &&
            consecutiveDictationContinuationBypasses > MAX_DICTATION_CONTINUATION_BYPASSES
        val isSilenceRollover = manualHoldBypass || ((!enforceMinDebounce || reason == REASON_SILENCE_TIMEOUT_LOOP) && !isCappedDictationContinuation)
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
        restartJob = scope.launch(mainDispatcher) {
            delay(safeDelayMs)
            val stillActive = isContinuousModeEnabled() ||
                isPassiveWakeListeningEnabled() ||
                isPassiveWakeSessionActive ||
                isInChatDictationMode
            if (!isTransientFocusLoss && !isTransientAudioFocusLoss && !shouldAbortListening() && stillActive && !_isListening.value) {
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
        restoreSystemStreamAfterStartChime()
        if (isOnMainThread()) {
            try {
                speechRecognizer?.cancel()
            } catch (_: Exception) {
            }
        } else {
            scope.launch(mainDispatcher) {
                try {
                    speechRecognizer?.cancel()
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * Handles AudioManager audio focus transitions for SpeechRecognizer:
     * - On [AudioManager.AUDIOFOCUS_LOSS_TRANSIENT] (`-2`, and [AudioManager.AUDIOFOCUS_LOSS] `-1`),
     *   sets [isTransientAudioFocusLoss] = `true` and calls `SpeechRecognizer.cancel()` — does NOT restart immediately.
     * - Does NOT yield on [AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK].
     * - On [AudioManager.AUDIOFOCUS_GAIN] (`1`), checks [isTransientAudioFocusLoss] and only restarts
     *   listening after a 500ms debounced delay ([AUDIOFOCUS_GAIN_REARM_DEBOUNCE_MS]).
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
                recordTrace(
                    "AUDIOFOCUS_YIELD",
                    "response=$responseLabel focusChange=$focusChange isTransientAudioFocusLoss=true -> calling SpeechRecognizer.cancel() without immediate restart"
                )
                cancelRecognizerOnTransientAudioFocusLoss()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                isTransientAudioFocusLoss = true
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
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE -> {
                val hadGenuineLoss = isTransientAudioFocusLoss || isTransientFocusLoss || isWaitingForFocusRecovery
                isTransientAudioFocusLoss = false
                isWaitingForFocusRecovery = false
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
                    scheduleAudioFocusGainRearm(delayMs = AUDIOFOCUS_GAIN_REARM_DEBOUNCE_MS)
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
    fun scheduleAudioFocusGainRearm(delayMs: Long = AUDIOFOCUS_GAIN_REARM_DEBOUNCE_MS) {
        val nowWallMs = System.currentTimeMillis()
        val sameProcessServiceBounce =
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
            isIntentionallyPaused = true
            isPassiveWakeSessionActive = false
            isWaitingForFocusRecovery = false
            clearWakeHandoffLatch(reason = "stop_intentionally_paused")
            setInChatDictationMode(false, forceClearWakeLatch = true)
        }
        if (markIntentionallyPaused || (!isInChatDictationMode && !isWakeHandoffLatched)) {
            wakeHandoffSettleJob?.cancel()
            wakeHandoffSettleJob = null
        }
        if (markIntentionallyPaused || !isInChatDictationMode) {
            clearDictationSilencePromptInternal()
        }
        if (markIntentionallyPaused || isIntentionallyPaused || isAsleep) {
            WakeWordVoiceService.isForegroundCoordinatorOwningMic = false
            WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
        }
        transientFocusRecoveryJob?.cancel()
        transientFocusRecoveryJob = null
        restartJob?.cancel()
        restartJob = null
        trailingSilenceDebounceJob?.cancel()
        trailingSilenceDebounceJob = null
        dictationSilenceTimerJob?.cancel()
        dictationSilenceTimerJob = null
        lastPartialCandidates = emptyList()
        isRecognizerSessionActive = false
        _isListening.value = false
        _liveRmsDb.value = 0f
        restoreSystemStreamAfterStartChime()
        refreshMutexSnapshotFlow()

        if (!hadActiveSession && (!markIntentionallyPaused || wasAlreadyIntentionallyPaused)) {
            return
        }

        recordTrace(
            "STOP_LISTENING",
            "markIntentionallyPaused=$markIntentionallyPaused wasListening=$wasListening extSrActive=${WakeWordVoiceService.isExternalSpeechRecognizerActive.value}",
            warnIfOffMain = true
        )
        if (hadActiveSession) {
            if (isOnMainThread()) {
                try {
                    speechRecognizer?.stopListening()
                    speechRecognizer?.cancel()
                } catch (_: Exception) {
                }
            } else {
                scope.launch(mainDispatcher) {
                    try {
                        speechRecognizer?.stopListening()
                        speechRecognizer?.cancel()
                    } catch (_: Exception) {
                    }
                }
            }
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
        val instanceToDestroy = speechRecognizer
        speechRecognizer = null
        recordTrace(
            "RESET_RECOGNIZER_INSTANCE",
            "recreationCount=$recognizerRecreationCount rapidWindowCount=$rapidRecreationWindowCount hadInstance=${instanceToDestroy != null}",
            warnIfOffMain = true
        )
        if (instanceToDestroy != null) {
            if (isOnMainThread()) {
                try {
                    instanceToDestroy.cancel()
                } catch (_: Exception) {
                }
                try {
                    instanceToDestroy.destroy()
                } catch (_: Exception) {
                }
            } else {
                scope.launch(mainDispatcher) {
                    try {
                        instanceToDestroy.cancel()
                    } catch (_: Exception) {
                    }
                    try {
                        instanceToDestroy.destroy()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    /**
     * Destroys the underlying [SpeechRecognizer] instance and fully releases the Processing Mutex
     * (`isProcessing = false`) and all pending jobs when the feature is turned off or backgrounded.
     */
    fun destroy(markIntentionallyPaused: Boolean = true) {
        destroyCount++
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
        trailingSilenceDebounceJob?.cancel()
        trailingSilenceDebounceJob = null
        clearAccumulatedDictationState()
        cancelProcessingWatchdog()
        dictationInPlaceTransitionAtMs = 0L
        lastWakeHandoffDictationStartAtMs = 0L
        lastPartialCandidates = emptyList()
        isRecognizerSessionActive = false
        isProcessing = false
        isTurnProcessingLocked = false
        setManualHoldActive(false, reason = "destroy")
        setInChatDictationMode(false, forceClearWakeLatch = true)
        if (markIntentionallyPaused) {
            isIntentionallyPaused = true
            isPassiveWakeSessionActive = false
        }
        WakeWordVoiceService.isForegroundCoordinatorOwningMic = false
        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
        _isListening.value = false
        _liveRmsDb.value = 0f
        restoreSystemStreamAfterStartChime()
        recordTrace(
            "DESTROY",
            "markIntentionallyPaused=$markIntentionallyPaused isProcessing=false destroyCount=$destroyCount extSrActive=false destroying SpeechRecognizer instance",
            warnIfOffMain = true
        )
        val recognizerToDestroy = speechRecognizer
        speechRecognizer = null
        if (recognizerToDestroy != null) {
            if (isOnMainThread()) {
                try {
                    recognizerToDestroy.cancel()
                } catch (_: Exception) {
                }
                try {
                    recognizerToDestroy.destroy()
                } catch (_: Exception) {
                }
            } else {
                scope.launch(mainDispatcher) {
                    try {
                        recognizerToDestroy.cancel()
                    } catch (_: Exception) {
                    }
                    try {
                        recognizerToDestroy.destroy()
                    } catch (_: Exception) {
                    }
                }
            }
        }
        refreshMutexSnapshotFlow()
    }

    /**
     * The refactored [RecognitionListener] with debounced error handling, idle cutoff threshold,
     * `isIntentionallyPaused` / sleep / processing guards, `STREAM_SYSTEM` chime restoration,
     * and full callback-chain thread/mutex diagnostic tracing.
     */
    val recognitionListener: RecognitionListener = object : RecognitionListener {

        override fun onReadyForSpeech(params: Bundle?) {
            // Restore STREAM_SYSTEM as soon as the recognizer is ready so normal system sounds work
            restoreSystemStreamAfterStartChime()
            consecutiveTransientErrors = 0
            isWaitingForFocusRecovery = false
            _isListening.value = true
            if (isInChatDictationMode) {
                armDictationSilencePromptTimer(resetStartTime = false)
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
            // User started speaking — reset idle timeout counter and trigger barge-in if TTS is playing
            consecutiveIdleTimeouts = 0
            _isListening.value = true
            if (isInChatDictationMode) {
                lastDictationSpeechActivityEpochMs = clockMs()
                dictationSilenceTimerJob?.cancel()
                dictationSilenceTimerJob = null
                resetDictationSilenceActivityOnSpeechOrInput(rearmTimer = true)
            }
            recordTrace("CB_ON_BEGINNING_OF_SPEECH", "speech onset detected", warnIfOffMain = true)
            onBargeInSpeechDetected()
            onStatusMessage("Detecting speech...")
        }

        override fun onRmsChanged(rmsdB: Float) {
            val normalizedRms = rmsdB.coerceIn(0f, 10f)
            pushRmsSample(normalizedRms)
            onRmsChangedCallback(normalizedRms)
        }

        override fun onBufferReceived(buffer: ByteArray?) {
            if (buffer != null && buffer.isNotEmpty()) {
                onAudioBufferReceived(buffer)
            }
        }

        override fun onEndOfSpeech() {
            // CRITICAL: Never call startListening() inside onEndOfSpeech().
            // Wait for onResults() or onError() so we never enter a rapid restart loop.
            lastEndOfSpeechEpochMs = clockMs()
            _isListening.value = false
            _liveRmsDb.value = 0f
            recordTrace("CB_ON_END_OF_SPEECH", "speech ended; awaiting onResults/onError", warnIfOffMain = true)
        }

        override fun onError(error: Int) {
            val stateAtError = computeCurrentSpeechLoopUiState()
            trailingSilenceDebounceJob?.cancel()
            trailingSilenceDebounceJob = null
            isRecognizerSessionActive = false
            _isListening.value = false
            _liveRmsDb.value = 0f
            restoreSystemStreamAfterStartChime()
            val errorLabel = errorCodeToString(error)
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
                    onReadyStateChanged(
                        false,
                        "Microphone permission required for wake-word listening"
                    )
                }

                SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                SpeechRecognizer.ERROR_NO_MATCH -> {
                    // 1. Reset idleTimeouts and transientErrors counters so they do not hit an arbitrary max-retry limit
                    consecutiveIdleTimeouts = 0
                    consecutiveTransientErrors = 0

                    val wasDictating = isInChatDictationMode
                    val bufferedPartials = lastPartialCandidates
                    lastPartialCandidates = emptyList()

                    Timber.tag(TAG).d(
                        "onError(%s) silence rollover | wasDictating=%b bufferedPartials=%d -> resetting counters (idle=0, transient=0) & bypassing rate-limiter (150ms)",
                        errorLabel,
                        wasDictating,
                        bufferedPartials.size
                    )

                    if (wasDictating) {
                        val customWakeWordsForPartial = runCatching { activeWakeWordsProvider() }.getOrDefault(emptyList())
                        val cleanBufferedPartial = bufferedPartials.firstOrNull()?.let { raw ->
                            val (hadWake, stripped) = extractWakeTriggeredTranscript(raw, customWakeWordsForPartial)
                            if (hadWake) stripped.trim() else raw.trim()
                        }.orEmpty()
                        val configuredSilenceThresholdMs = runCatching { dictationSilenceThresholdMsProvider() }
                            .getOrDefault(0L)
                            .coerceAtLeast(0L)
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

                    onSilenceTimeoutDuringVoiceTurn()

                    // 2. Graceful Rollover: In Android, ERROR_NO_MATCH (7) and ERROR_SPEECH_TIMEOUT (6) are
                    //    standard silence callbacks, not fatal errors. Do not abort with CB_ON_ERROR_RESTART_ABORTED.
                    //    If in passive wake listening or hands-free mode, gracefully restart by calling scheduleRestart(delayMs = 150).
                    val passiveOrHandsFree = isContinuousModeEnabled() ||
                        isPassiveWakeListeningEnabled() ||
                        isHandsFreeMode ||
                        isPassiveWakeSessionActive
                    if (passiveOrHandsFree && !isAsleep && !isIntentionallyPaused && !isTransientFocusLoss && !isTransientAudioFocusLoss) {
                        if (wasDictating) {
                            cancelProcessingWatchdog()
                            isProcessing = false
                        }
                        if (!autoStartOnWindowFocus && !isInChatDictationMode) {
                            startPassivePcmSpotterMonitoring(reason = "silence_timeout_pcm_spotter_handoff")
                        } else if (!shouldAbortListening()) {
                            scheduleRestart(delayMs = SILENCE_TIMEOUT_ROLLOVER_DELAY_MS, reason = REASON_SILENCE_TIMEOUT_LOOP)
                        }
                    } else if (!passiveOrHandsFree && !isInChatDictationMode) {
                        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                        refreshMutexSnapshotFlow()
                    }
                }

                SpeechRecognizer.ERROR_CLIENT -> {
                    val wasDictating = isInChatDictationMode
                    if (isProcessing && (isTurnProcessingLocked || isExternalGuardBlocked() || !wasDictating)) {
                        lastEndOfSpeechEpochMs = 0L
                        lastPartialCandidates = emptyList()
                        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                        refreshMutexSnapshotFlow()
                        Timber.tag(TAG).d(
                            "onError(ERROR_CLIENT): suppressed active-turn state clear during teardown (isProcessing=true lock=%b extGuard=%b wasDictating=%b)",
                            isTurnProcessingLocked,
                            isExternalGuardBlocked(),
                            wasDictating
                        )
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
                            WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
                            resetRecognizerInstanceInternal()
                            refreshMutexSnapshotFlow()
                            val retryDelayMs = com.example.util.AppSettingsManager
                                .getVoiceResponseDelayMs(appContext)
                                .coerceAtLeast(WAKE_TO_DICTATION_SETTLE_DELAY_MS)
                            Timber.tag(TAG).w(
                                "onError(ERROR_CLIENT): continuous Hands-Free Chat / wake dictation self-heal | stagedLen=%d -> recreated SR, keeping dictating=true & retrying in %dms",
                                combinedStaged.length,
                                retryDelayMs
                            )
                            recordTrace(
                                "CB_ON_ERROR_CLIENT_DICTATION_RECREATE_RETRY",
                                "wasDictating=true continuousChat=${shouldKeepContinuousChatDictation()} stagedLen=${combinedStaged.length} retryDelayMs=$retryDelayMs"
                            )
                            restartJob?.cancel()
                            wakeHandoffSettleJob?.cancel()
                            wakeHandoffSettleJob = null
                            restartJob = scope.launch(mainDispatcher) {
                                delay(retryDelayMs)
                                if (isInChatDictationMode &&
                                    !isAsleep &&
                                    !isIntentionallyPaused &&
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
                        resetRecognizerInstanceInternal()
                        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                        refreshMutexSnapshotFlow()
                        Timber.tag(TAG).w(
                            "onError(ERROR_CLIENT): dictation/post-onEndOfSpeech recovery | wasDictating=%b rightAfterEndOfSpeech=%b stagedLen=%d -> reset processing=false, dictating=false, destroyed stale SR, scheduling 500ms PCM spotter handoff",
                            wasDictating,
                            rightAfterEndOfSpeech,
                            combinedStaged.length
                        )
                        recordTrace(
                            "CB_ON_ERROR_CLIENT_DICTATION_RECOVERY",
                            "wasDictating=$wasDictating rightAfterEndOfSpeech=$rightAfterEndOfSpeech stagedLen=${combinedStaged.length} processing=false dictating=false cooldownMs=$ERROR_CLIENT_DICTATION_COOLDOWN_MS"
                        )
                        restartJob?.cancel()
                        restartJob = scope.launch(mainDispatcher) {
                            delay(ERROR_CLIENT_DICTATION_COOLDOWN_MS)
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
                                WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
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
                        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                        refreshMutexSnapshotFlow()
                        Timber.tag(TAG).d("onError(ERROR_CLIENT): transient focus loss hard-kill -> reset processing=false & waiting for focus")
                        recordTrace(
                            "CB_ON_ERROR_CLIENT_TRANSIENT_FOCUS_HARD_KILL",
                            "isTransientFocusLoss=true processing=false extSrActive=false loopState=${computeCurrentSpeechLoopUiState().name} -> skipping immediate recreation"
                        )
                        if (passiveOrContinuousActive && !isAsleep) {
                            scheduleSingleBoundedTransientFocusRecovery(reason = "error_client_transient_focus_hard_kill")
                        }
                        return
                    }
                    if (passiveOrContinuousActive && !isAsleep) {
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
                            WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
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
                        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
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
            trailingSilenceDebounceJob?.cancel()
            trailingSilenceDebounceJob = null
            lastEndOfSpeechEpochMs = 0L
            lastPartialCandidates = emptyList()
            isRecognizerSessionActive = false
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
                        val configuredSilenceThresholdMs = runCatching { dictationSilenceThresholdMsProvider() }
                            .getOrDefault(0L)
                            .coerceAtLeast(0L)
                        lastDictationSpeechActivityEpochMs = clockMs()
                        resetDictationSilenceActivityOnSpeechOrInput(rearmTimer = true)

                        if (hadWakePrefix && effectiveDictationSegment.isBlank()) {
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
                            if (!isManualHoldActive) {
                                scheduleDictationTrueSilenceFinalize(resolveEffectiveDictationSilenceFinalizeMs())
                            }
                            if (!isAsleep && !isIntentionallyPaused && !isTransientFocusLoss && !isTransientAudioFocusLoss) {
                                scheduleRestart(
                                    delayMs = if (isManualHoldActive) 0L else SILENCE_TIMEOUT_ROLLOVER_DELAY_MS,
                                    reason = REASON_DICTATION_PHRASE_CONTINUATION
                                )
                            }
                            handledTerminalAction = true
                        }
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
                } else if (wasDictating) {
                    val configuredSilenceThresholdMs = runCatching { dictationSilenceThresholdMsProvider() }
                        .getOrDefault(0L)
                        .coerceAtLeast(0L)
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
            val matches = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.map { it.trim() }
                ?.filter { it.isNotBlank() }
                .orEmpty()
            if (matches.isNotEmpty()) {
                consecutiveIdleTimeouts = 0
                val customWakeWords = runCatching { activeWakeWordsProvider() }.getOrDefault(emptyList())
                val effectiveMatches = if (isInChatDictationMode) {
                    lastDictationSpeechActivityEpochMs = clockMs()
                    dictationSilenceTimerJob?.cancel()
                    dictationSilenceTimerJob = null
                    resetDictationSilenceActivityOnSpeechOrInput(rearmTimer = true)
                    val (hadWakePrefix, strippedPartial) = extractWakeTriggeredTranscript(matches.first(), customWakeWords)
                    if (hadWakePrefix && strippedPartial.isBlank()) {
                        lastPartialCandidates = emptyList()
                        recordTrace(
                            "DICTATION_WAKE_PREFIX_STRIPPED_KEEP_LISTENING",
                            "partial wake phrase stripped while already dictating"
                        )
                        onBargeInSpeechDetected()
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
                onBargeInSpeechDetected()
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
                val configuredSilenceThresholdMs = runCatching { dictationSilenceThresholdMsProvider() }
                    .getOrDefault(0L)
                    .coerceAtLeast(0L)
                val shouldDebounceInChatDictation = isInChatDictationMode &&
                    !isManualHoldActive &&
                    combinedPreviewMatches.first().length >= 2
                val effectivePartialDebounceMs = if (isInChatDictationMode) {
                    resolveEffectiveDictationSilenceFinalizeMs()
                } else {
                    TRAILING_SILENCE_DEBOUNCE_MS.coerceAtLeast(MIN_PARTIAL_SILENCE_FINALIZE_MS)
                }
                trailingSilenceDebounceJob?.cancel()
                if (!isManualHoldActive && !hasCompoundPrefix && ((extracted != null && extracted.second.length >= 3) || shouldDebounceInChatDictation)) {
                    trailingSilenceDebounceJob = scope.launch(mainDispatcher) {
                        delay(effectivePartialDebounceMs)
                        if (isManualHoldActive) {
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
                                try {
                                    speechRecognizer?.stopListening()
                                } catch (_: Exception) {
                                }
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
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {
            recordTrace("CB_ON_EVENT", "eventType=$eventType", warnIfOffMain = true)
        }
    }
}
