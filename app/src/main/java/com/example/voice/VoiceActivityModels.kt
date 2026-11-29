package com.example.voice

import com.example.util.NetworkConnectionState

/**
 * Real-time user-facing Activity state of Gemi's voice recognition & command pipeline.
 */
enum class VoiceActivityPhase(
    val label: String,
    val shortLabel: String,
    val description: String
) {
    LISTENING(
        label = "Listening",
        shortLabel = "Listening",
        description = "Gemi is actively listening for wake words and spoken commands"
    ),
    PAUSED(
        label = "Paused",
        shortLabel = "Paused",
        description = "Voice recognition is paused or standing by"
    ),
    PROCESSING(
        label = "Processing",
        shortLabel = "Processing",
        description = "Parsing spoken input, routing command, or generating Gemini response"
    ),
    RECONNECTING(
        label = "Reconnecting",
        shortLabel = "Reconnecting",
        description = "Recovering speech recognizer session or waiting for network stability"
    ),
    ERROR_OFFLINE(
        label = "Error / Offline",
        shortLabel = "Offline",
        description = "Voice service encountered a recognition fault or lost network connectivity"
    )
}

/**
 * 1.5-second cancellable confirmation state shown on the Activity indicator when a spoken
 * Keyword Dictionary match targets a navigational or destructive action (Guard 1).
 */
data class PendingDictionaryConfirmation(
    val confirmationId: Long,
    val ruleId: String,
    val matchedKeyword: String,
    val targetLabel: String,
    val targetChatId: Long? = null,
    val targetTurnId: Long? = null,
    val functionType: KeywordAppFunction? = null,
    val starterPrompt: String? = null,
    val spokenTranscript: String = "",
    val remainingMs: Long = DEFAULT_CONFIRMATION_WINDOW_MS,
    val totalDurationMs: Long = DEFAULT_CONFIRMATION_WINDOW_MS,
    val timeoutPolicy: NavigationGateTimeoutPolicy = NavigationGateTimeoutPolicy.AUTO_EXECUTE_ON_TIMEOUT,
    val triggerSequenceEpoch: Long = 0L,
    val triggerFingerprint: String = "",
    val wasDictatingBeforeGate: Boolean = false,
    val preGateDraftSnapshot: String = "",
    val preGatePreviewSnapshot: String = "",
    val preGateAccumulatedSegmentsSnapshot: List<String> = emptyList(),
    val activePromptTextSnapshot: String = "",
    val selectionRangeSnapshotStart: Int = 0,
    val selectionRangeSnapshotEnd: Int = 0,
    val dictationSegmentBufferSnapshot: List<String> = emptyList()
) {
    companion object {
        const val DEFAULT_CONFIRMATION_WINDOW_MS = 1500L
    }

    val progressFraction: Float
        get() = if (totalDurationMs <= 0L) 0f else (remainingMs.toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 1f)
}

/**
 * Aggregated real-time state rendered by the floating Zoned Activity & Sync Pill
 * and mirrored in the Top Status Bar and Chat Header.
 */
data class VoiceActivityIndicatorState(
    val phase: VoiceActivityPhase = VoiceActivityPhase.PAUSED,
    val isDictating: Boolean = false,
    val isNetworkConnected: Boolean = true,
    val rmsDb: Float = 0f,
    val statusDetail: String = "",
    val lastErrorLabel: String? = null,
    val pendingConfirmation: PendingDictionaryConfirmation? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
)

object VoiceActivityStateResolver {

    fun resolve(
        serviceState: ServiceRecognitionState,
        coordinatorLoopState: SpeechRecognitionCoordinator.SpeechLoopUiState,
        isHandsFreeActive: Boolean,
        isWakeManagerListening: Boolean,
        isCoordinatorListening: Boolean,
        isGenerating: Boolean,
        isSleepMode: Boolean,
        lowPowerModeEnabled: Boolean,
        isInChatDictationActive: Boolean,
        networkState: NetworkConnectionState,
        recentErrorLabel: String? = null,
        isReconnectingHint: Boolean = false,
        rmsDb: Float = 0f,
        pendingConfirmation: PendingDictionaryConfirmation? = null,
        isOfflineProcessingMode: Boolean = false
    ): VoiceActivityIndicatorState {
        val isConnected = networkState.isConnected
        val activelyCapturing = !isSleepMode && !lowPowerModeEnabled && (
            isWakeManagerListening ||
                isCoordinatorListening ||
                serviceState.isListening ||
                serviceState.phase == ServiceRecognitionPhase.PASSIVE_WAKE ||
                serviceState.phase == ServiceRecognitionPhase.DICTATING ||
                isInChatDictationActive
            )

        val phase = when {
            pendingConfirmation != null ||
                isGenerating ||
                coordinatorLoopState == SpeechRecognitionCoordinator.SpeechLoopUiState.PROCESSING ||
                serviceState.phase == ServiceRecognitionPhase.PROCESSING -> {
                VoiceActivityPhase.PROCESSING
            }

            !isOfflineProcessingMode && !recentErrorLabel.isNullOrBlank() && !activelyCapturing && (isHandsFreeActive || isInChatDictationActive) -> {
                VoiceActivityPhase.ERROR_OFFLINE
            }

            !isOfflineProcessingMode && !isConnected && (isHandsFreeActive || activelyCapturing || isInChatDictationActive) -> {
                if (isReconnectingHint || serviceState.phase == ServiceRecognitionPhase.RECONNECTING) {
                    VoiceActivityPhase.RECONNECTING
                } else {
                    VoiceActivityPhase.ERROR_OFFLINE
                }
            }

            isReconnectingHint || serviceState.phase == ServiceRecognitionPhase.RECONNECTING -> {
                VoiceActivityPhase.RECONNECTING
            }

            isSleepMode || lowPowerModeEnabled || serviceState.phase == ServiceRecognitionPhase.PAUSED -> {
                VoiceActivityPhase.PAUSED
            }

            activelyCapturing ||
                coordinatorLoopState == SpeechRecognitionCoordinator.SpeechLoopUiState.PASSIVE_LISTENING ||
                coordinatorLoopState == SpeechRecognitionCoordinator.SpeechLoopUiState.DICTATING -> {
                VoiceActivityPhase.LISTENING
            }

            isHandsFreeActive -> VoiceActivityPhase.RECONNECTING
            else -> VoiceActivityPhase.PAUSED
        }

        val detail = when {
            pendingConfirmation != null -> {
                val secs = String.format(
                    java.util.Locale.US,
                    "%.1fs",
                    (pendingConfirmation.remainingMs.coerceAtLeast(0L) / 1000f)
                )
                if (pendingConfirmation.timeoutPolicy == NavigationGateTimeoutPolicy.REQUIRE_CONFIRMATION_OR_CANCEL_ON_TIMEOUT) {
                    "Confirm \"${pendingConfirmation.targetLabel}\" or tap Cancel ($secs)"
                } else {
                    "Tap to cancel: ${pendingConfirmation.targetLabel} ($secs)"
                }
            }
            phase == VoiceActivityPhase.ERROR_OFFLINE && !isConnected -> "Network disconnected"
            phase == VoiceActivityPhase.ERROR_OFFLINE && !recentErrorLabel.isNullOrBlank() -> recentErrorLabel
            phase == VoiceActivityPhase.PROCESSING && isGenerating -> "Gemini responding"
            phase == VoiceActivityPhase.PROCESSING -> "Processing speech"
            phase == VoiceActivityPhase.RECONNECTING -> serviceState.statusMessage.ifBlank { "Recovering mic session" }
            phase == VoiceActivityPhase.LISTENING && (isInChatDictationActive || serviceState.isDictating) -> "Active dictation"
            phase == VoiceActivityPhase.LISTENING && !isConnected && isOfflineProcessingMode -> "Offline local keyword detection"
            phase == VoiceActivityPhase.LISTENING -> "Mic live"
            isSleepMode -> "Sleep mode"
            lowPowerModeEnabled -> "Low power standby"
            else -> "Tap to listen"
        }

        return VoiceActivityIndicatorState(
            phase = phase,
            isDictating = isInChatDictationActive ||
                serviceState.isDictating ||
                coordinatorLoopState == SpeechRecognitionCoordinator.SpeechLoopUiState.DICTATING,
            isNetworkConnected = isConnected,
            rmsDb = maxOf(rmsDb, serviceState.rmsDb),
            statusDetail = detail,
            lastErrorLabel = recentErrorLabel,
            pendingConfirmation = pendingConfirmation,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    fun resolve(
        isHandsFreeEnabled: Boolean,
        isListening: Boolean,
        isSleepMode: Boolean,
        isProcessing: Boolean = false,
        isNetworkConnected: Boolean = true,
        audioRmsDb: Float = 0f,
        recentErrorLabel: String? = null,
        isReconnectingHint: Boolean = false,
        pendingConfirmation: PendingDictionaryConfirmation? = null,
        isOfflineProcessingMode: Boolean = false
    ): VoiceActivityIndicatorState {
        val phase = when {
            pendingConfirmation != null || isProcessing -> VoiceActivityPhase.PROCESSING
            !isOfflineProcessingMode && !recentErrorLabel.isNullOrBlank() && !isListening -> VoiceActivityPhase.ERROR_OFFLINE
            !isOfflineProcessingMode && !isNetworkConnected && (isHandsFreeEnabled || isListening) -> VoiceActivityPhase.ERROR_OFFLINE
            isReconnectingHint -> VoiceActivityPhase.RECONNECTING
            isSleepMode -> VoiceActivityPhase.PAUSED
            isListening -> VoiceActivityPhase.LISTENING
            isHandsFreeEnabled -> VoiceActivityPhase.RECONNECTING
            else -> VoiceActivityPhase.PAUSED
        }
        val detail = when (phase) {
            VoiceActivityPhase.LISTENING -> if (!isNetworkConnected && isOfflineProcessingMode) {
                "Offline local keyword detection"
            } else {
                "Mic live"
            }
            VoiceActivityPhase.PROCESSING -> "Processing speech"
            VoiceActivityPhase.RECONNECTING -> "Recovering mic session"
            VoiceActivityPhase.ERROR_OFFLINE -> recentErrorLabel ?: "Network disconnected"
            VoiceActivityPhase.PAUSED -> if (isSleepMode) "Sleep mode" else "Tap to listen"
        }
        return VoiceActivityIndicatorState(
            phase = phase,
            isDictating = false,
            isNetworkConnected = isNetworkConnected,
            rmsDb = audioRmsDb,
            statusDetail = detail,
            lastErrorLabel = recentErrorLabel,
            pendingConfirmation = pendingConfirmation,
            updatedAtMs = System.currentTimeMillis()
        )
    }
}
