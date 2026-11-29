package com.example.voice

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import com.example.util.AppSettingsManager
import com.example.util.NotificationDeliveryMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Single source of truth for which audio component currently owns the microphone lease.
 */
enum class VoiceMicOwner(val label: String) {
    NONE("NONE"),
    WAKE_STANDBY("WAKE_STANDBY"),
    COORDINATOR_PASSIVE("COORDINATOR_PASSIVE"),
    DICTATING("DICTATING"),
    TTS_YIELD("TTS_YIELD")
}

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
 * Deferred audible cue entry stored inside [DeferredAudibleQueue] while [AudioStateMediator]
 * is not in [VoiceActivityState.IDLE].
 */
data class DeferredAudibleAlert(
    val id: Long,
    val category: String,
    val summary: String,
    val enqueuedAtMs: Long,
    val chimeAction: (() -> Unit)? = null
)

/**
 * Thread-safe bounded queue holding suppressed audible chimes/alerts with a 60-second TTL.
 */
class DeferredAudibleQueue(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val maxCapacity: Int = DEFAULT_MAX_CAPACITY
) {
    private val lock = Any()
    private val entries = ArrayDeque<DeferredAudibleAlert>()

    fun enqueue(alert: DeferredAudibleAlert, nowMs: Long = alert.enqueuedAtMs): Int {
        synchronized(lock) {
            val expiredCount = pruneExpiredLocked(nowMs)
            while (entries.size >= maxCapacity) {
                entries.removeFirst()
            }
            entries.addLast(alert)
            return expiredCount
        }
    }

    fun pruneExpired(nowMs: Long): Int {
        synchronized(lock) {
            return pruneExpiredLocked(nowMs)
        }
    }

    /**
     * Atomically removes expired alerts (`nowMs - enqueuedAtMs > ttlMs`), drains all remaining
     * valid alerts, and clears the queue.
     *
     * @return Pair of `(validAlerts, expiredCount)`.
     */
    fun drainValidWithStats(nowMs: Long): Pair<List<DeferredAudibleAlert>, Int> {
        synchronized(lock) {
            val expiredCount = pruneExpiredLocked(nowMs)
            if (entries.isEmpty()) {
                return emptyList<DeferredAudibleAlert>() to expiredCount
            }
            val valid = entries.toList()
            entries.clear()
            return valid to expiredCount
        }
    }

    fun size(): Int = synchronized(lock) { entries.size }

    fun snapshot(): List<DeferredAudibleAlert> = synchronized(lock) { entries.toList() }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    private fun pruneExpiredLocked(nowMs: Long): Int {
        if (entries.isEmpty()) return 0
        var removed = 0
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val item = iterator.next()
            if (nowMs - item.enqueuedAtMs > ttlMs) {
                iterator.remove()
                removed++
            }
        }
        return removed
    }

    companion object {
        const val DEFAULT_TTL_MS = 60_000L
        const val DEFAULT_MAX_CAPACITY = 64
    }
}

/**
 * Snapshot of [AudioStateMediator]'s live audio-focus discipline, suppression counts,
 * deferred queue depth, playback lease state, and isolated modal registry.
 */
data class AudioDisciplineState(
    val voiceActivityState: VoiceActivityState = VoiceActivityState.IDLE,
    val isVisualHapticOnlyMode: Boolean = false,
    val suppressedAudibleCount: Int = 0,
    val deferredAudibleCount: Int = 0,
    val consolidatedChimeCount: Int = 0,
    val expiredDeferredCount: Int = 0,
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
 * Centralized AudioStateMediator & Voice-State Dispatcher (Upgrade #2).
 *
 * Responsibilities:
 * 1. Global Audio-State Gating & Deferred Audible Consolidation:
 *    - Monitors unified [VoiceActivityState] (`LISTENING`, `DICTATING`, `PROCESSING`, `RECONNECTING`, `IDLE`).
 *    - When `voiceActivityState != IDLE` (or Non-Auditory Navigation Gate is locked), suppresses
 *      audible chimes/tones immediately, keeps alerts visual/haptic & non-blocking, and enqueues
 *      them into a thread-safe [DeferredAudibleQueue] with a 60-second TTL.
 *    - Once returning to `IDLE`, starts a `POST_TTS_SETTLE_BUFFER_MS` (`300L` ms) settle timer.
 *      If `IDLE` is sustained for `>= 300ms`, expired alerts (`> 60s`) are discarded and all valid
 *      pending alerts coalesce into exactly ONE single consolidated soft chime.
 *      If voice activity resumes before `300ms` completes, the pending flush is cancelled cleanly.
 * 2. User-Initiated Playback Handoff:
 *    - Pauses passive Hands-Free mic capture under a tokenized lease before user-initiated
 *      MediaPlayer / AudioTrack / ExoPlayer playback begins, and reliably resumes Hands-Free
 *      via [releaseUserPlaybackSession] across completion, error, stop, and `try/finally` paths.
 * 3. Isolated Modal Registry:
 *    - Tracks active modal prompts/dialogs so transcripts are gated by [UtteranceShapeFilter] and
 *      [CommandUtteranceFilter].
 */
object AudioStateMediator : UserPlaybackLeaseCoordinator {

    const val DEFERRED_ALERT_TTL_MS = DeferredAudibleQueue.DEFAULT_TTL_MS
    const val POST_TTS_SETTLE_BUFFER_MS = WakeWordManager.POST_TTS_SETTLE_BUFFER_MS

    private val alertIdSeq = AtomicLong(0L)
    private val leaseTokenSeq = AtomicLong(0L)
    private val playbackLock = Any()
    private val settleLock = Any()

    private val deferredQueue = DeferredAudibleQueue(ttlMs = DEFERRED_ALERT_TTL_MS)

    @Volatile
    private var clockMsProvider: () -> Long = { System.currentTimeMillis() }

    @Volatile
    private var settleDispatcher: CoroutineDispatcher = Dispatchers.Default

    @Volatile
    private var settleScope: CoroutineScope = CoroutineScope(SupervisorJob() + settleDispatcher)

    @Volatile
    private var idleSettleFlushJob: Job? = null

    @Volatile
    private var consolidatedChimeOverride: ((List<DeferredAudibleAlert>) -> Unit)? = null

    private val _voiceActivityState = MutableStateFlow(VoiceActivityState.IDLE)
    val voiceActivityState: StateFlow<VoiceActivityState> = _voiceActivityState.asStateFlow()

    private val _micOwner = MutableStateFlow(VoiceMicOwner.NONE)
    val micOwner: StateFlow<VoiceMicOwner> = _micOwner.asStateFlow()

    private val _hasPassiveOrActiveAudioFocus = MutableStateFlow(false)
    val hasPassiveOrActiveAudioFocus: StateFlow<Boolean> = _hasPassiveOrActiveAudioFocus.asStateFlow()

    fun updateMicOwner(owner: VoiceMicOwner) {
        _micOwner.value = owner
    }

    fun updateAudioFocusHeld(held: Boolean) {
        _hasPassiveOrActiveAudioFocus.value = held
    }

    @Volatile
    private var syncedHapticPulseJob: Job? = null

    @Volatile
    var lastScheduledHapticSyncOffsetMs: Int = 0
        private set

    private val syncedHapticSeq = AtomicLong(0L)

    fun getSyncedHapticDispatchCount(): Long = syncedHapticSeq.get()

    /**
     * Synchronizes tactile feedback with audio feedback start by delaying the haptic pulse by
     * [offsetMsOverride] (defaults to [com.example.haptics.HapticLightConfig.hapticAudioSyncOffsetMs],
     * e.g. `+18ms`) when positive, preventing disjointed feedback under high CPU usage.
     *
     * If the user configures a negative offset (`-50ms..-1ms` to pre-fire the motor before audio),
     * fires the haptic immediately and returns the recommended positive audio pre-delay (`-offset`).
     */
    fun scheduleSyncedHapticPulse(
        offsetMsOverride: Int? = null,
        onFireHaptic: (appliedOffsetMs: Int) -> Unit
    ): Long {
        val configuredOffset = (offsetMsOverride
            ?: com.example.haptics.HapticLightPreferenceRepository.configState.value.hapticAudioSyncOffsetMs)
            .coerceIn(
                com.example.haptics.HapticLightConfig.MIN_AUDIO_SYNC_OFFSET_MS,
                com.example.haptics.HapticLightConfig.MAX_AUDIO_SYNC_OFFSET_MS
            )
        lastScheduledHapticSyncOffsetMs = configuredOffset
        syncedHapticSeq.incrementAndGet()
        if (configuredOffset <= 0) {
            runCatching { onFireHaptic(configuredOffset) }
            return (-configuredOffset).toLong()
        }
        synchronized(settleLock) {
            syncedHapticPulseJob?.cancel()
            syncedHapticPulseJob = settleScope.launch {
                delay(configuredOffset.toLong())
                runCatching { onFireHaptic(configuredOffset) }
            }
        }
        return 0L
    }

    /**
     * Dispatches confidence-tiered wake-word haptic feedback aligned with audio cue start via [scheduleSyncedHapticPulse]
     * using the active device-specific [com.example.haptics.DeviceHapticOffsetProfile] when present.
     */
    fun dispatchSyncedWakeWordHaptic(
        context: Context,
        matchedPhrase: String,
        confidenceScore: Float = 1.0f,
        threshold: Float = 0.75f,
        offsetMsOverride: Int? = null
    ): Long {
        val triggerMs = clockMsProvider()
        val audioSensorNanos = com.example.haptics.HapticManager.currentSensorElapsedNanos()
        val hwTarget = com.example.profile.HardwareTargetKey.detectFromBuild(
            smallestScreenWidthDp = context.resources?.configuration?.smallestScreenWidthDp ?: 412
        )
        val config = com.example.haptics.HapticLightPreferenceRepository.configState.value
        val resolvedDeviceOffset = offsetMsOverride ?: config.resolveEffectiveWakeOffsetMs(hwTarget.name)
        return scheduleSyncedHapticPulse(offsetMsOverride = resolvedDeviceOffset) { appliedOffset ->
            com.example.haptics.HapticManager.triggerWakeWordConfidenceHaptic(
                context = context,
                matchedPhrase = matchedPhrase,
                confidenceScore = confidenceScore,
                threshold = threshold,
                audioTriggerTimestampMs = triggerMs,
                appliedSyncOffsetMs = appliedOffset,
                audioSensorElapsedNanos = audioSensorNanos
            )
        }
    }

    /**
     * Dispatches System Error haptic alert respecting the dedicated System Error DataStore toggle.
     */
    fun dispatchSystemErrorHaptic(
        context: Context,
        errorReason: String
    ): Boolean {
        return com.example.haptics.HapticManager.triggerSystemErrorHaptic(
            context = context,
            errorReason = errorReason,
            audioTriggerTimestampMs = clockMsProvider()
        )
    }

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

    fun configureForTest(
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        clockMs: () -> Long = { System.currentTimeMillis() },
        onConsolidatedChime: ((List<DeferredAudibleAlert>) -> Unit)? = null
    ) {
        synchronized(settleLock) {
            idleSettleFlushJob?.cancel()
            idleSettleFlushJob = null
            settleDispatcher = dispatcher
            settleScope = CoroutineScope(SupervisorJob() + dispatcher)
            clockMsProvider = clockMs
            consolidatedChimeOverride = onConsolidatedChime
        }
    }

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
        val nowMs = clockMsProvider()
        val previousState: VoiceActivityState
        synchronized(settleLock) {
            previousState = _voiceActivityState.value
            _voiceActivityState.value = newState
            val gateLocked = _disciplineState.value.isNonAuditoryNavigationGateActive
            _disciplineState.update { current ->
                current.copy(
                    voiceActivityState = newState,
                    isVisualHapticOnlyMode = newState.isAudioGated || gateLocked,
                    deferredAudibleCount = deferredQueue.size(),
                    updatedAtMs = nowMs
                )
            }
            if (newState != VoiceActivityState.IDLE || gateLocked) {
                idleSettleFlushJob?.cancel()
                idleSettleFlushJob = null
            } else {
                scheduleIdleSettleFlushLocked()
            }
        }
        if (previousState != newState) {
            if (newState == VoiceActivityState.LISTENING ||
                newState == VoiceActivityState.DICTATING ||
                newState == VoiceActivityState.PROCESSING
            ) {
                scheduleSyncedHapticPulse {
                    com.example.haptics.HapticFeedbackManager.onVoiceActivityTransition(
                        oldState = previousState,
                        newState = newState
                    )
                }
            } else {
                com.example.haptics.HapticFeedbackManager.onVoiceActivityTransition(
                    oldState = previousState,
                    newState = newState
                )
            }
        }
    }

    fun setNonAuditoryNavigationGateActive(active: Boolean) {
        val nowMs = clockMsProvider()
        synchronized(settleLock) {
            val current = _disciplineState.value
            if (current.isNonAuditoryNavigationGateActive != active) {
                _disciplineState.update { state ->
                    state.copy(
                        isNonAuditoryNavigationGateActive = active,
                        isVisualHapticOnlyMode = state.voiceActivityState.isAudioGated || active,
                        updatedAtMs = nowMs
                    )
                }
            }
            if (active || _voiceActivityState.value != VoiceActivityState.IDLE) {
                idleSettleFlushJob?.cancel()
                idleSettleFlushJob = null
            } else if (deferredQueue.size() > 0) {
                scheduleIdleSettleFlushLocked()
            }
        }
    }

    fun isNonAuditoryNavigationGateLocked(): Boolean =
        _disciplineState.value.isNonAuditoryNavigationGateActive

    fun shouldSuppressAudibleFeedback(overrideState: VoiceActivityState? = null): Boolean {
        val state = overrideState ?: _voiceActivityState.value
        return state.isAudioGated || _disciplineState.value.isNonAuditoryNavigationGateActive
    }

    fun getDeferredQueueSnapshot(): List<DeferredAudibleAlert> = deferredQueue.snapshot()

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
     * When `voiceActivityState != IDLE` (or navigation gate is active):
     * - Suppresses [audibleAction] immediately to prevent `AUDIOFOCUS_LOSS_TRANSIENT` interrupts.
     * - Enqueues the alert into [DeferredAudibleQueue] with a 60-second TTL for consolidated
     *   replay after `IDLE` settles for `>= 300ms`.
     * - Triggers subtle haptic feedback (if [context] and [hapticPattern] are provided) and emits
     *   a non-blocking visual alert event when [emitVisualBanner] is true.
     *
     * @return `true` if [audibleAction] executed immediately (`IDLE`), or `false` if suppressed & deferred.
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
            val nowMs = clockMsProvider()
            val alert = DeferredAudibleAlert(
                id = alertIdSeq.incrementAndGet(),
                category = category,
                summary = summary,
                enqueuedAtMs = nowMs,
                chimeAction = audibleAction
            )
            val prunedOnEnqueue = deferredQueue.enqueue(alert, nowMs)
            recordSuppressedAudibleCue(category, summary, nowMs, prunedOnEnqueue)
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
     * non-blocking visual/haptic-only presentation and deferring [audibleChime] whenever
     * `voiceActivityState != IDLE`.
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
        val nowMs = clockMsProvider()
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
                val alert = DeferredAudibleAlert(
                    id = alertIdSeq.incrementAndGet(),
                    category = category,
                    summary = "$title: $message",
                    enqueuedAtMs = nowMs,
                    chimeAction = audibleChime
                )
                val prunedOnEnqueue = deferredQueue.enqueue(alert, nowMs)
                recordSuppressedAudibleCue(category, "$title: $message", nowMs, prunedOnEnqueue)
            } else {
                runCatching { audibleChime() }
            }
        }

        val event = InAppVisualAlertEvent(
            id = alertIdSeq.incrementAndGet(),
            title = title,
            message = message,
            category = category,
            visualHapticOnly = gated,
            timestampMs = nowMs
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
            visualHapticOnly = visualHapticOnly,
            timestampMs = clockMsProvider()
        )
        _inAppVisualAlert.value = event
        return event
    }

    private fun scheduleIdleSettleFlushLocked() {
        idleSettleFlushJob?.cancel()
        if (deferredQueue.size() <= 0) {
            idleSettleFlushJob = null
            return
        }
        lateinit var launchedJob: Job
        launchedJob = settleScope.launch {
            delay(POST_TTS_SETTLE_BUFFER_MS)
            val validAlerts: List<DeferredAudibleAlert>
            val expiredCount: Int
            val chimeOverride: ((List<DeferredAudibleAlert>) -> Unit)?
            synchronized(settleLock) {
                if (idleSettleFlushJob !== launchedJob) {
                    return@launch
                }
                if (_voiceActivityState.value != VoiceActivityState.IDLE ||
                    _disciplineState.value.isNonAuditoryNavigationGateActive
                ) {
                    return@launch
                }
                idleSettleFlushJob = null
                val nowMs = clockMsProvider()
                val drained = deferredQueue.drainValidWithStats(nowMs)
                validAlerts = drained.first
                expiredCount = drained.second
                chimeOverride = consolidatedChimeOverride
                _disciplineState.update { current ->
                    current.copy(
                        deferredAudibleCount = deferredQueue.size(),
                        expiredDeferredCount = current.expiredDeferredCount + expiredCount,
                        consolidatedChimeCount = if (validAlerts.isNotEmpty()) {
                            current.consolidatedChimeCount + 1
                        } else {
                            current.consolidatedChimeCount
                        },
                        updatedAtMs = nowMs
                    )
                }
            }
            if (validAlerts.isNotEmpty()) {
                playSingleConsolidatedSoftChime(validAlerts, chimeOverride)
            }
        }
        idleSettleFlushJob = launchedJob
    }

    private fun playSingleConsolidatedSoftChime(
        validAlerts: List<DeferredAudibleAlert>,
        overridePlayer: ((List<DeferredAudibleAlert>) -> Unit)?
    ) {
        if (overridePlayer != null) {
            runCatching { overridePlayer(validAlerts) }
            return
        }
        val latestAction = validAlerts.lastOrNull { it.chimeAction != null }?.chimeAction
        if (latestAction != null) {
            runCatching { latestAction() }
            return
        }
        runCatching {
            val toneGen = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 42)
            try {
                toneGen.startTone(ToneGenerator.TONE_PROP_BEEP, 90)
            } finally {
                toneGen.release()
            }
        }
    }

    private fun recordSuppressedAudibleCue(
        category: String,
        summary: String,
        nowMs: Long = clockMsProvider(),
        expiredPrunedCount: Int = 0
    ) {
        _disciplineState.update { current ->
            val updatedCategories = (current.suppressedAlertCategories + category).takeLast(12)
            current.copy(
                suppressedAudibleCount = current.suppressedAudibleCount + 1,
                deferredAudibleCount = deferredQueue.size(),
                expiredDeferredCount = current.expiredDeferredCount + expiredPrunedCount,
                suppressedAlertCategories = updatedCategories,
                lastSuppressedAlertSummary = "$category: $summary",
                updatedAtMs = nowMs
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
                    updatedAtMs = clockMsProvider()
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
                    updatedAtMs = clockMsProvider()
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
                        updatedAtMs = clockMsProvider()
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
                updatedAtMs = clockMsProvider()
            )
        }
    }

    fun isIsolatedModalActive(): Boolean = _disciplineState.value.activeIsolatedModalIds.isNotEmpty()

    fun resetForTest() {
        synchronized(settleLock) {
            idleSettleFlushJob?.cancel()
            idleSettleFlushJob = null
            syncedHapticPulseJob?.cancel()
            syncedHapticPulseJob = null
            lastScheduledHapticSyncOffsetMs = 0
            syncedHapticSeq.set(0L)
            deferredQueue.clear()
            clockMsProvider = { System.currentTimeMillis() }
            settleDispatcher = Dispatchers.Default
            settleScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            consolidatedChimeOverride = null
        }
        synchronized(playbackLock) {
            activeLeaseToken = null
            handsFreePausedByLease = false
            isHandsFreeActiveProvider = { false }
            pauseHandsFreeForPlaybackHook = null
            resumeHandsFreeAfterPlaybackHook = null
        }
        _voiceActivityState.value = VoiceActivityState.IDLE
        _micOwner.value = VoiceMicOwner.NONE
        _hasPassiveOrActiveAudioFocus.value = false
        _disciplineState.value = AudioDisciplineState()
        _inAppVisualAlert.value = null
    }
}
