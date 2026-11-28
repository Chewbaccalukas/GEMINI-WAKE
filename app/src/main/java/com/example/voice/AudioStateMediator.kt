package com.example.voice

import android.content.Context
import com.example.util.AppSettingsManager
import com.example.util.NotificationDeliveryMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

/**
 * Canonical 5-state voice activity model enforced app-wide by [AudioStateMediator].
 */
enum class VoiceActivityState(val displayLabel: String) {
    LISTENING("Listening"),
    DICTATING("Dictating"),
    PROCESSING("Processing"),
    RECONNECTING("Reconnecting"),
    IDLE("Idle");

    val isAudioGated: Boolean
        get() = this != IDLE

    val isMicCapturing: Boolean
        get() = this == LISTENING || this == DICTATING || this == RECONNECTING

    companion object {
        fun fromIndicatorState(indicator: VoiceActivityIndicatorState): VoiceActivityState {
            return when (indicator.phase) {
                VoiceActivityPhase.LISTENING -> if (indicator.isDictating) DICTATING else LISTENING
                VoiceActivityPhase.PROCESSING -> PROCESSING
                VoiceActivityPhase.RECONNECTING -> RECONNECTING
                VoiceActivityPhase.PAUSED,
                VoiceActivityPhase.ERROR_OFFLINE -> IDLE
            }
        }

        fun fromRuntimeSignals(
            servicePhase: ServiceRecognitionPhase,
            coordinatorLoopState: SpeechRecognitionCoordinator.SpeechLoopUiState,
            isDictating: Boolean,
            isGenerating: Boolean
        ): VoiceActivityState {
            return when {
                isDictating ||
                    servicePhase == ServiceRecognitionPhase.DICTATING ||
                    coordinatorLoopState == SpeechRecognitionCoordinator.SpeechLoopUiState.DICTATING -> DICTATING

                isGenerating ||
                    servicePhase == ServiceRecognitionPhase.PROCESSING ||
                    coordinatorLoopState == SpeechRecognitionCoordinator.SpeechLoopUiState.PROCESSING -> PROCESSING

                servicePhase == ServiceRecognitionPhase.RECONNECTING -> RECONNECTING

                servicePhase == ServiceRecognitionPhase.PASSIVE_WAKE ||
                    coordinatorLoopState == SpeechRecognitionCoordinator.SpeechLoopUiState.PASSIVE_LISTENING -> LISTENING

                else -> IDLE
            }
        }
    }
}

/**
 * Snapshot of [AudioStateMediator]'s live audio-focus discipline, suppression counts,
 * playback lease state, and isolated modal registry.
 */
data class AudioDisciplineState(
    val voiceActivityState: VoiceActivityState = VoiceActivityState.IDLE,
    val isVisualHapticOnlyMode: Boolean = false,
    val suppressedAudibleCount: Int = 0,
    val suppressedAlertCategories: List<String> = emptyList(),
    val lastSuppressedAlertSummary: String? = null,
    val isHandsFreePausedForUserPlayback: Boolean = false,
    val activePlaybackLeaseToken: Long? = null,
    val activeIsolatedModalIds: Set<String> = emptySet(),
    val isNonAuditoryNavigationGateActive: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Visual-only or visual+haptic in-app alert event dispatched without audible focus steal
 * whenever [VoiceActivityState] is not [VoiceActivityState.IDLE].
 */
data class InAppVisualAlertEvent(
    val id: Long,
    val title: String,
    val message: String,
    val category: String,
    val visualHapticOnly: Boolean,
    val timestampMs: Long = System.currentTimeMillis()
)

interface UserPlaybackLeaseCoordinator {
    fun acquireUserPlaybackSession(source: String): Long
    fun releaseUserPlaybackSession(token: Long, reason: String = "playback_complete")
}

/**
 * Centralized AudioStateMediator & Voice-State Dispatcher.
 *
 * Responsibilities:
 * 1. Global Audio-State Gating:
 *    - Monitors unified [VoiceActivityState] (`LISTENING`, `DICTATING`, `PROCESSING`, `RECONNECTING`, `IDLE`).
 *    - When `voiceActivityState != IDLE`, enforces visual/haptic-only dispatches across
 *      Snackbars, Dialogs, In-App Banners, ToneGenerator/SoundPool cues, and Notifications.
 *    - Skips delayed audible chimes when returning to `IDLE` (visual/haptic only; zero stale chimes).
 * 2. User-Initiated Playback Handoff:
 *    - Pauses passive Hands-Free mic capture under a tokenized lease before user-initiated
 *      MediaPlayer / AudioTrack / ExoPlayer playback begins, and reliably resumes Hands-Free
 *      via [releaseUserPlaybackSession] across completion, error, stop, and `try/finally` paths.
 * 3. Isolated Modal Registry:
 *    - Tracks active modal prompts/dialogs so transcripts are gated by [CommandUtteranceFilter].
 */
object AudioStateMediator : UserPlaybackLeaseCoordinator {

    private val alertIdSeq = AtomicLong(0L)
    private val leaseTokenSeq = AtomicLong(0L)
    private val playbackLock = Any()

    private val _voiceActivityState = MutableStateFlow(VoiceActivityState.IDLE)
    val voiceActivityState: StateFlow<VoiceActivityState> = _voiceActivityState.asStateFlow()

    private val _disciplineState = MutableStateFlow(AudioDisciplineState())
    val disciplineState: StateFlow<AudioDisciplineState> = _disciplineState.asStateFlow()

    private val _inAppVisualAlert = MutableStateFlow<InAppVisualAlertEvent?>(null)
    val inAppVisualAlert: StateFlow<InAppVisualAlertEvent?> = _inAppVisualAlert.asStateFlow()

    @Volatile
    private var activeLeaseToken: Long? = null

    @Volatile
    private var handsFreePausedByLease: Boolean = false

    @Volatile
    private var isHandsFreeActiveProvider: () -> Boolean = { false }

    @Volatile
    private var pauseHandsFreeForPlaybackHook: ((String) -> Unit)? = null

    @Volatile
    private var resumeHandsFreeAfterPlaybackHook: ((String) -> Unit)? = null

    fun registerHandsFreePlaybackHooks(
        isHandsFreeActive: () -> Boolean,
        onPauseForPlayback: (String) -> Unit,
        onResumeAfterPlayback: (String) -> Unit
    ) {
        synchronized(playbackLock) {
            isHandsFreeActiveProvider = isHandsFreeActive
            pauseHandsFreeForPlaybackHook = onPauseForPlayback
            resumeHandsFreeAfterPlaybackHook = onResumeAfterPlayback
        }
    }

    fun updateVoiceActivityState(
        newState: VoiceActivityState,
        @Suppress("UNUSED_PARAMETER") source: String = ""
    ) {
        val previous = _voiceActivityState.value
        _voiceActivityState.value = newState
        _disciplineState.update { current ->
            // Returning to IDLE intentionally keeps prior alerts visual/haptic only and skips delayed chimes.
            current.copy(
                voiceActivityState = newState,
                isVisualHapticOnlyMode = newState.isAudioGated,
                updatedAtMs = System.currentTimeMillis()
            )
        }
        if (previous != VoiceActivityState.IDLE && newState == VoiceActivityState.IDLE) {
            // Ensure no delayed chime queue exists; visual/haptic events already delivered remain non-audible.
            _disciplineState.update { it.copy(isVisualHapticOnlyMode = false) }
        }
    }

    fun setNonAuditoryNavigationGateActive(active: Boolean) {
        _disciplineState.update { current ->
            if (current.isNonAuditoryNavigationGateActive == active) {
                current
            } else {
                current.copy(
                    isNonAuditoryNavigationGateActive = active,
                    isVisualHapticOnlyMode = current.voiceActivityState.isAudioGated || active,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
        }
    }

    fun isNonAuditoryNavigationGateLocked(): Boolean =
        _disciplineState.value.isNonAuditoryNavigationGateActive

    fun shouldSuppressAudibleFeedback(overrideState: VoiceActivityState? = null): Boolean {
        val state = overrideState ?: _voiceActivityState.value
        return state.isAudioGated || _disciplineState.value.isNonAuditoryNavigationGateActive
    }

    /**
     * Enforces visual/haptic-only notification delivery whenever [VoiceActivityState] != [VoiceActivityState.IDLE].
     */
    fun resolveEffectiveNotificationDeliveryMode(
        configuredMode: NotificationDeliveryMode,
        overrideState: VoiceActivityState? = null
    ): NotificationDeliveryMode {
        if (!shouldSuppressAudibleFeedback(overrideState)) {
            return configuredMode
        }
        return when (configuredMode) {
            NotificationDeliveryMode.AUDIBLE -> NotificationDeliveryMode.VIBRATION
            NotificationDeliveryMode.VIBRATION -> NotificationDeliveryMode.VIBRATION
            NotificationDeliveryMode.SILENT -> NotificationDeliveryMode.SILENT
        }
    }

    /**
     * Dispatches a system cue (ToneGenerator / SoundPool / chime).
     *
     * When `voiceActivityState != IDLE`:
     * - Suppresses [audibleAction] completely to prevent AUDIOFOCUS_LOSS_TRANSIENT interrupts.
     * - Triggers subtle haptic feedback (if [context] and [hapticPattern] are provided) and emits
     *   a visual alert event.
     * - Skips any delayed chime replay upon returning to IDLE.
     *
     * @return `true` if [audibleAction] executed (`IDLE`), or `false` if suppressed (`!= IDLE`).
     */
    fun dispatchSystemCue(
        context: Context? = null,
        category: String,
        summary: String,
        hapticPattern: HapticPatternType? = HapticPatternType.VOICE_COMMAND_TRIGGERED,
        emitVisualBanner: Boolean = false,
        audibleAction: () -> Unit
    ): Boolean {
        val gated = shouldSuppressAudibleFeedback()
        if (gated) {
            recordSuppressedAudibleCue(category, summary)
            if (context != null && hapticPattern != null) {
                runCatching {
                    AudioCommandSanitizer.triggerHapticFeedback(
                        context = context,
                        pattern = hapticPattern,
                        reason = "Visual/haptic gated cue ($category): $summary",
                        bypassDebounce = false
                    )
                }
            }
            if (emitVisualBanner) {
                emitVisualAlert(
                    title = category,
                    message = summary,
                    category = category,
                    visualHapticOnly = true
                )
            }
            return false
        }

        if (context != null && hapticPattern != null) {
            runCatching {
                AudioCommandSanitizer.triggerHapticFeedback(
                    context = context,
                    pattern = hapticPattern,
                    reason = "$category: $summary",
                    bypassDebounce = false
                )
            }
        }
        runCatching { audibleAction() }
        return true
    }

    /**
     * Dispatches an in-app alert (for Snackbars, Banners, or Dialog notices) enforcing
     * visual/haptic-only presentation whenever `voiceActivityState != IDLE`.
     */
    fun dispatchInAppAlert(
        context: Context? = null,
        title: String,
        message: String,
        category: String = "IN_APP",
        hapticPattern: HapticPatternType? = HapticPatternType.VOICE_COMMAND_TRIGGERED,
        emitGlobalBanner: Boolean = true,
        audibleChime: (() -> Unit)? = null
    ): InAppVisualAlertEvent {
        val gated = shouldSuppressAudibleFeedback()
        if (context != null && hapticPattern != null) {
            runCatching {
                val quietMode = runCatching { AppSettingsManager.isQuietModeEnabled(context) }.getOrDefault(false)
                if (!quietMode) {
                    AudioCommandSanitizer.triggerHapticFeedback(
                        context = context,
                        pattern = hapticPattern,
                        reason = "In-app alert ($category): $title",
                        bypassDebounce = false
                    )
                }
            }
        }

        if (audibleChime != null) {
            if (gated) {
                recordSuppressedAudibleCue(category, "$title: $message")
            } else {
                runCatching { audibleChime() }
            }
        }

        val event = InAppVisualAlertEvent(
            id = alertIdSeq.incrementAndGet(),
            title = title,
            message = message,
            category = category,
            visualHapticOnly = gated
        )
        if (emitGlobalBanner) {
            _inAppVisualAlert.value = event
        }
        return event
    }

    fun consumeInAppVisualAlert(eventId: Long) {
        if (_inAppVisualAlert.value?.id == eventId) {
            _inAppVisualAlert.value = null
        }
    }

    fun emitVisualAlert(
        title: String,
        message: String,
        category: String,
        visualHapticOnly: Boolean = shouldSuppressAudibleFeedback()
    ): InAppVisualAlertEvent {
        val event = InAppVisualAlertEvent(
            id = alertIdSeq.incrementAndGet(),
            title = title,
            message = message,
            category = category,
            visualHapticOnly = visualHapticOnly
        )
        _inAppVisualAlert.value = event
        return event
    }

    private fun recordSuppressedAudibleCue(category: String, summary: String) {
        _disciplineState.update { current ->
            val updatedCategories = (current.suppressedAlertCategories + category).takeLast(12)
            current.copy(
                suppressedAudibleCount = current.suppressedAudibleCount + 1,
                suppressedAlertCategories = updatedCategories,
                lastSuppressedAlertSummary = "$category: $summary",
                updatedAtMs = System.currentTimeMillis()
            )
        }
    }

    /**
     * Acquires a tokenized playback lease for user-initiated audio playback (MediaPlayer, AudioTrack, ExoPlayer).
     * If Hands-Free listening/reconnecting is active, pauses Hands-Free mic capture BEFORE playback begins.
     *
     * Callers MUST guarantee [releaseUserPlaybackSession] is invoked in `try/finally`,
     * `MediaPlayer.OnCompletionListener`, `MediaPlayer.OnErrorListener`, and `stop()`/`release()`.
     */
    override fun acquireUserPlaybackSession(source: String): Long {
        var pauseHook: ((String) -> Unit)? = null
        val token: Long
        synchronized(playbackLock) {
            token = leaseTokenSeq.incrementAndGet()
            val shouldPauseHandsFree = !handsFreePausedByLease && (
                isHandsFreeActiveProvider() ||
                    _voiceActivityState.value == VoiceActivityState.LISTENING ||
                    _voiceActivityState.value == VoiceActivityState.RECONNECTING
                )
            if (shouldPauseHandsFree) {
                handsFreePausedByLease = true
                pauseHook = pauseHandsFreeForPlaybackHook
            }
            activeLeaseToken = token
            _disciplineState.update { current ->
                current.copy(
                    isHandsFreePausedForUserPlayback = handsFreePausedByLease,
                    activePlaybackLeaseToken = token,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
        }

        if (pauseHook != null) {
            runCatching { pauseHook?.invoke("user_playback_pause:$source") }
        }
        return token
    }

    /**
     * Idempotently releases the playback lease identified by [token] and resumes Hands-Free
     * mic capture if it was suspended by this lease.
     */
    override fun releaseUserPlaybackSession(token: Long, reason: String) {
        if (token <= 0L) return
        var resumeHook: ((String) -> Unit)? = null
        synchronized(playbackLock) {
            if (activeLeaseToken != token) {
                return
            }
            activeLeaseToken = null
            if (handsFreePausedByLease) {
                handsFreePausedByLease = false
                resumeHook = resumeHandsFreeAfterPlaybackHook
            }
            _disciplineState.update { current ->
                current.copy(
                    isHandsFreePausedForUserPlayback = false,
                    activePlaybackLeaseToken = null,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
        }
        if (resumeHook != null) {
            runCatching { resumeHook?.invoke("user_playback_resume:$reason") }
        }
    }

    fun forceReleaseAllPlaybackSessions(reason: String = "teardown") {
        val currentToken = synchronized(playbackLock) { activeLeaseToken }
        if (currentToken != null) {
            releaseUserPlaybackSession(currentToken, reason)
        } else {
            var resumeHook: ((String) -> Unit)? = null
            synchronized(playbackLock) {
                if (handsFreePausedByLease) {
                    handsFreePausedByLease = false
                    resumeHook = resumeHandsFreeAfterPlaybackHook
                }
                _disciplineState.update {
                    it.copy(
                        isHandsFreePausedForUserPlayback = false,
                        activePlaybackLeaseToken = null,
                        updatedAtMs = System.currentTimeMillis()
                    )
                }
            }
            if (resumeHook != null) {
                runCatching { resumeHook?.invoke(reason) }
            }
        }
    }

    fun setIsolatedModalActive(modalId: String, active: Boolean) {
        val cleanId = modalId.trim()
        if (cleanId.isEmpty()) return
        _disciplineState.update { current ->
            val nextSet = if (active) {
                current.activeIsolatedModalIds + cleanId
            } else {
                current.activeIsolatedModalIds - cleanId
            }
            current.copy(
                activeIsolatedModalIds = nextSet,
                updatedAtMs = System.currentTimeMillis()
            )
        }
    }

    fun isIsolatedModalActive(): Boolean = _disciplineState.value.activeIsolatedModalIds.isNotEmpty()

    fun resetForTest() {
        synchronized(playbackLock) {
            activeLeaseToken = null
            handsFreePausedByLease = false
            isHandsFreeActiveProvider = { false }
            pauseHandsFreeForPlaybackHook = null
            resumeHandsFreeAfterPlaybackHook = null
        }
        _voiceActivityState.value = VoiceActivityState.IDLE
        _disciplineState.value = AudioDisciplineState()
        _inAppVisualAlert.value = null
    }
}
