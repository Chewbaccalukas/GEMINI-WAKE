package com.example.navigation

import com.example.voice.AudioStateMediator
import com.example.voice.GateControlIntentType
import com.example.voice.UtteranceShapeFilter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Snapshot of the user's active composer prompt, cursor selection, and dictation segments
 * captured right before entering the 1.5s non-auditory countdown gate.
 */
data class PromptBufferSnapshot(
    val text: String = "",
    val selectionStart: Int = 0,
    val selectionEnd: Int = 0,
    val dictationSegments: List<String> = emptyList(),
    val previewText: String = "",
    val wasDictating: Boolean = false
)

enum class GateStatus {
    IDLE,
    COUNTING_DOWN,
    CONFIRMED,
    CANCELLED,
    TIMED_OUT
}

/**
 * Visual progress and safety snapshot exposed by [NonAuditoryNavigationGate] for
 * `DraggableSyncStatusBarPill` and ViewModel observers.
 *
 * `progress` advances from `0.0f` at countdown start to `1.0f` at 1500ms completion.
 */
data class GateState(
    val isActive: Boolean = false,
    val progress: Float = 0.0f,
    val remainingMs: Long = 0L,
    val totalDurationMs: Long = NonAuditoryNavigationGate.DEFAULT_COUNTDOWN_MS,
    val targetLabel: String = "",
    val isDestructive: Boolean = false,
    val status: GateStatus = GateStatus.IDLE,
    val gateId: Long = 0L,
    val triggerFingerprint: String = "",
    val snapshot: PromptBufferSnapshot? = null,
    val bailOutReason: String? = null,
    val acousticSilenceEnforced: Boolean = false
)

/**
 * Non-Auditory Navigation Gate (`com.example.navigation.NonAuditoryNavigationGate`):
 *
 * - Runs a non-blocking 1.5-second (1500ms) countdown gate for navigational hops & destructive targets.
 * - Acoustic Silence Invariant: Strictly enforces zero TTS speech announcements and zero audio
 *   beeps/chimes while active via [AudioStateMediator.setNonAuditoryNavigationGateActive].
 * - Visual Progress: Exposes `StateFlow<GateState>` with `progress` (`0.0f` -> `1.0f`) across 1500ms
 *   for `DraggableSyncStatusBarPill`.
 * - Dual Bail-out Paths:
 *   a. Physical: Single tap on the status pill calls [cancelByTap].
 *   b. Vocal: Incoming speech matching `"cancel"`, `"abort"`, or `"back"` calls [cancel] via [onIncomingSpeech].
 * - State Preservation Invariant: Never clears or wipes the user's active dictation buffer or prompt
 *   text on cancel; cleanly restores the prior text, selection range, and dictation segments.
 */
class NonAuditoryNavigationGate(
    private val dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val tickIntervalMs: Long = DEFAULT_TICK_INTERVAL_MS
) {
    companion object {
        const val DEFAULT_COUNTDOWN_MS = 1500L
        const val DEFAULT_TICK_INTERVAL_MS = 50L
        private const val MODAL_KEY = "non_auditory_navigation_gate"

        val VOCAL_CANCEL_KEYWORDS: Set<String> = setOf("cancel", "abort", "back")
    }

    private data class ActiveCallbacks(
        val gateId: Long,
        val snapshot: PromptBufferSnapshot,
        val onTick: ((remainingMs: Long, progress: Float) -> Unit)?,
        val onRestoreSnapshot: ((PromptBufferSnapshot) -> Unit)?,
        val onConfirmExecute: () -> Unit,
        val onCancelled: ((reason: String, timedOutWithoutConfirmation: Boolean, restoredSnapshot: PromptBufferSnapshot) -> Unit)?
    )

    private val _gateState = MutableStateFlow(GateState())
    val gateState: StateFlow<GateState> = _gateState.asStateFlow()

    private val _restoredSnapshot = MutableStateFlow<PromptBufferSnapshot?>(null)
    val restoredSnapshot: StateFlow<PromptBufferSnapshot?> = _restoredSnapshot.asStateFlow()

    private var countdownJob: Job? = null
    private var activeCallbacks: ActiveCallbacks? = null
    private var nextGateId: Long = 1L

    /**
     * Starts a non-blocking 1500ms silent countdown gate. Never emits TTS or audio chimes.
     */
    fun triggerGate(
        scope: CoroutineScope,
        targetLabel: String,
        isDestructive: Boolean = false,
        snapshot: PromptBufferSnapshot = PromptBufferSnapshot(),
        triggerFingerprint: String = "",
        totalDurationMs: Long = DEFAULT_COUNTDOWN_MS,
        onTick: ((remainingMs: Long, progress: Float) -> Unit)? = null,
        onRestoreSnapshot: ((PromptBufferSnapshot) -> Unit)? = null,
        onConfirmExecute: () -> Unit,
        onCancelled: ((reason: String, timedOutWithoutConfirmation: Boolean, restoredSnapshot: PromptBufferSnapshot) -> Unit)? = null
    ): Long {
        countdownJob?.cancel()
        countdownJob = null

        val safeDurationMs = totalDurationMs.coerceAtLeast(1L)
        val gateId = nextGateId++
        val safeSnapshot = snapshot.copy(
            selectionStart = snapshot.selectionStart.coerceIn(0, snapshot.text.length),
            selectionEnd = snapshot.selectionEnd.coerceIn(0, snapshot.text.length),
            dictationSegments = snapshot.dictationSegments.toList()
        )

        activeCallbacks = ActiveCallbacks(
            gateId = gateId,
            snapshot = safeSnapshot,
            onTick = onTick,
            onRestoreSnapshot = onRestoreSnapshot,
            onConfirmExecute = onConfirmExecute,
            onCancelled = onCancelled
        )

        // Acoustic Silence Invariant: silence all TTS announcements & system chimes/beeps.
        AudioStateMediator.setNonAuditoryNavigationGateActive(true)
        AudioStateMediator.setIsolatedModalActive(MODAL_KEY, true)

        _gateState.value = GateState(
            isActive = true,
            progress = 0.0f,
            remainingMs = safeDurationMs,
            totalDurationMs = safeDurationMs,
            targetLabel = targetLabel,
            isDestructive = isDestructive,
            status = GateStatus.COUNTING_DOWN,
            gateId = gateId,
            triggerFingerprint = triggerFingerprint,
            snapshot = safeSnapshot,
            bailOutReason = null,
            acousticSilenceEnforced = true
        )

        countdownJob = scope.launch(dispatcher) {
            val stepMs = tickIntervalMs.coerceIn(10L, safeDurationMs)
            var elapsedMs = 0L
            while (elapsedMs < safeDurationMs) {
                delay(stepMs)
                val current = _gateState.value
                if (!current.isActive || current.gateId != gateId) {
                    return@launch
                }
                elapsedMs = (elapsedMs + stepMs).coerceAtMost(safeDurationMs)
                val remaining = (safeDurationMs - elapsedMs).coerceAtLeast(0L)
                val progress = (elapsedMs.toFloat() / safeDurationMs.toFloat()).coerceIn(0.0f, 1.0f)
                _gateState.value = current.copy(
                    progress = progress,
                    remainingMs = remaining
                )
                activeCallbacks?.takeIf { it.gateId == gateId }?.onTick?.invoke(remaining, progress)
            }

            val finalState = _gateState.value
            val callbacks = activeCallbacks
            if (!finalState.isActive || finalState.gateId != gateId || callbacks == null || callbacks.gateId != gateId) {
                return@launch
            }

            if (isDestructive) {
                cancelInternal(
                    reason = "destructive_timeout_without_confirmation",
                    timedOutWithoutConfirmation = true
                )
            } else {
                completeExecutionInternal(
                    callbacks = callbacks,
                    finalState = finalState
                )
            }
        }
        return gateId
    }

    /**
     * Physical bail-out path: single tap on `DraggableSyncStatusBarPill` cancels immediately and
     * restores prior prompt text and selection untouched.
     */
    fun cancelByTap(reason: String = "status_pill_tap"): Boolean =
        cancel(reason = reason, timedOutWithoutConfirmation = false)

    /**
     * Vocal bail-out (and destructive confirmation) path:
     * Cancels when incoming final speech matches "cancel", "abort", or "back" (and standard
     * short cancel intents evaluated by [UtteranceShapeFilter]).
     */
    fun onIncomingSpeech(transcript: String, isFinal: Boolean = true): Boolean {
        val current = _gateState.value
        if (!current.isActive) return false

        val normalized = transcript.trim().lowercase()
        if (isFinal && normalized in VOCAL_CANCEL_KEYWORDS) {
            return cancel(reason = "voice_cancel:$normalized", timedOutWithoutConfirmation = false)
        }

        val controlEval = UtteranceShapeFilter.evaluateGateControlIntent(
            rawTranscript = transcript,
            isFinal = isFinal
        )
        return when (controlEval.intent) {
            GateControlIntentType.CANCEL -> {
                cancel(
                    reason = "voice_cancel:${controlEval.matchedToken ?: "cancel"}",
                    timedOutWithoutConfirmation = false
                )
            }
            GateControlIntentType.CONFIRM -> {
                confirmNow(reason = "voice_confirm:${controlEval.matchedToken ?: "confirm"}")
            }
            GateControlIntentType.NONE -> false
        }
    }

    /**
     * Immediately confirms and executes the gated target (used for explicit vocal confirmation on
     * destructive targets or user confirmation actions).
     */
    fun confirmNow(reason: String = "explicit_confirm"): Boolean {
        val current = _gateState.value
        val callbacks = activeCallbacks
        if (!current.isActive || callbacks == null || callbacks.gateId != current.gateId) {
            return false
        }
        countdownJob?.cancel()
        countdownJob = null
        completeExecutionInternal(
            callbacks = callbacks,
            finalState = current.copy(bailOutReason = reason)
        )
        return true
    }

    /**
     * Cancels the countdown and preserves/restores the user's prior prompt text, selection range,
     * and dictation buffer without wiping user state.
     */
    fun cancel(
        reason: String = "cancelled",
        timedOutWithoutConfirmation: Boolean = false
    ): Boolean {
        countdownJob?.cancel()
        countdownJob = null
        return cancelInternal(
            reason = reason,
            timedOutWithoutConfirmation = timedOutWithoutConfirmation
        )
    }

    fun clearRestoredSnapshot() {
        _restoredSnapshot.value = null
    }

    fun dispose() {
        countdownJob?.cancel()
        countdownJob = null
        activeCallbacks = null
        releaseSilenceLock()
        _gateState.value = GateState()
    }

    private fun completeExecutionInternal(
        callbacks: ActiveCallbacks,
        finalState: GateState
    ) {
        activeCallbacks = null
        releaseSilenceLock()
        _gateState.value = finalState.copy(
            isActive = false,
            progress = 1.0f,
            remainingMs = 0L,
            status = GateStatus.CONFIRMED,
            acousticSilenceEnforced = false
        )
        callbacks.onConfirmExecute()
    }

    private fun cancelInternal(
        reason: String,
        timedOutWithoutConfirmation: Boolean
    ): Boolean {
        val current = _gateState.value
        if (!current.isActive) return false
        val callbacks = activeCallbacks
        activeCallbacks = null
        releaseSilenceLock()

        val snapshotToRestore = callbacks?.snapshot ?: current.snapshot ?: PromptBufferSnapshot()
        _restoredSnapshot.value = snapshotToRestore

        _gateState.value = current.copy(
            isActive = false,
            status = if (timedOutWithoutConfirmation) GateStatus.TIMED_OUT else GateStatus.CANCELLED,
            bailOutReason = reason,
            acousticSilenceEnforced = false
        )

        // State Preservation Invariant: invoke restoration cleanly without clearing active buffers.
        callbacks?.onRestoreSnapshot?.invoke(snapshotToRestore)
        callbacks?.onCancelled?.invoke(reason, timedOutWithoutConfirmation, snapshotToRestore)
        return true
    }

    private fun releaseSilenceLock() {
        AudioStateMediator.setIsolatedModalActive(MODAL_KEY, false)
        AudioStateMediator.setNonAuditoryNavigationGateActive(false)
    }
}
