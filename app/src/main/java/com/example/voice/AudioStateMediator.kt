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

    fun toVoiceSessionState(): VoiceSessionState = when (this) {
        IDLE -> VoiceSessionState.IDLE
        PROCESSING -> VoiceSessionState.PROCESSING_TTS
        LISTENING,
        DICTATING,
        RECONNECTING -> VoiceSessionState.LISTENING
    }

    companion object {
        fun fromVoiceSessionState(
            sessionState: VoiceSessionState,
            isDictating: Boolean = false
        ): VoiceActivityState = when (sessionState) {
            VoiceSessionState.IDLE -> IDLE
            VoiceSessionState.LISTENING -> if (isDictating) DICTATING else LISTENING
            VoiceSessionState.PROCESSING_TTS -> PROCESSING
        }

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
                coordinatorLoopState == SpeechRecognitionCoordinator.SpeechLoopUiState.PAUSED_CONTENTION -> IDLE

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

enum class VoiceSessionRecoveryPhase(val displayLabel: String) {
    HEALTHY("Healthy"),
    RECOVERING("Recovering"),
    SETTLED_IDLE("Settled Idle")
}

data class VoiceSessionRecoveryState(
    val phase: VoiceSessionRecoveryPhase = VoiceSessionRecoveryPhase.HEALTHY,
    val attempt: Int = 0,
    val maxAttempts: Int = AudioStateMediator.MAX_TRANSIENT_RECOVERY_ATTEMPTS,
    val lastErrorLabel: String? = null,
    val nextBackoffMs: Long = 0L,
    val totalAutoResets: Int = 0,
    val lastSettledReason: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class VoiceSessionSyncResult(
    val synchronizedState: VoiceSessionState,
    val previousState: VoiceSessionState,
    val clearedTransientErrors: Boolean,
    val lowPowerOverrideActive: Boolean,
    val summary: String
)

/**
 * Snapshot of [AudioStateMediator]'s live audio-focus discipline, suppression counts,
 * deferred queue depth, playback lease state, TTS output gain/volume, and recovery phase.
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
    val baseTtsVolume: Float = 1.0f,
    val isTtsVolumeBoost3DbEnabled: Boolean = false,
    val effectiveTtsOutputVolume: Float = 1.0f,
    val ttsOutputGainMillibels: Int = 0,
    val voiceSessionRecoveryPhase: VoiceSessionRecoveryPhase = VoiceSessionRecoveryPhase.HEALTHY,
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

/**
 * Canonical v74.0 Audio-Route Haptic Latency Compensation table:
 * - [BUILTIN_MIC] / [WIRED_HEADSET] = `0ms`
 * - [USB_AUDIO] = `+25ms`
 * - [BLUETOOTH_AUDIO] (`BLUETOOTH_SCO` / `BLE_HEADSET` / `A2DP`) = `+85ms`
 * Total effective offset `(deviceProfileOffsetMs + defaultDeltaMs)` is strictly clamped to `-100..300ms`.
 */
enum class AudioRouteHapticKind(
    val id: String,
    val displayLabel: String,
    val defaultDeltaMs: Int
) {
    BUILTIN_MIC(
        id = "BUILTIN_MIC",
        displayLabel = "Built-In Microphone",
        defaultDeltaMs = AudioStateMediator.ROUTE_DELTA_BUILTIN_OR_WIRED_MS
    ),
    WIRED_HEADSET(
        id = "WIRED_HEADSET",
        displayLabel = "Wired Analog Headphones",
        defaultDeltaMs = AudioStateMediator.ROUTE_DELTA_BUILTIN_OR_WIRED_MS
    ),
    USB_AUDIO(
        id = "USB_AUDIO",
        displayLabel = "USB-C Digital Audio",
        defaultDeltaMs = AudioStateMediator.ROUTE_DELTA_USB_AUDIO_MS
    ),
    BLUETOOTH_AUDIO(
        id = "BLUETOOTH_AUDIO",
        displayLabel = "Bluetooth / BLE / A2DP Headphones",
        defaultDeltaMs = AudioStateMediator.ROUTE_DELTA_BLUETOOTH_AUDIO_MS
    );

    companion object {
        fun fromAudioDeviceType(deviceType: Int): AudioRouteHapticKind = when (deviceType) {
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
            android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER,
            android.media.AudioDeviceInfo.TYPE_BLE_BROADCAST,
            android.media.AudioDeviceInfo.TYPE_HEARING_AID -> BLUETOOTH_AUDIO

            android.media.AudioDeviceInfo.TYPE_USB_DEVICE,
            android.media.AudioDeviceInfo.TYPE_USB_ACCESSORY,
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET -> USB_AUDIO

            android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            android.media.AudioDeviceInfo.TYPE_LINE_ANALOG,
            android.media.AudioDeviceInfo.TYPE_LINE_DIGITAL,
            android.media.AudioDeviceInfo.TYPE_AUX_LINE -> WIRED_HEADSET

            else -> BUILTIN_MIC
        }

        fun fromRouteLabel(routeLabel: String?): AudioRouteHapticKind {
            val clean = routeLabel?.trim()?.uppercase().orEmpty()
            return when {
                clean.contains("BLUETOOTH") ||
                    clean.contains("SCO") ||
                    clean.contains("BLE") ||
                    clean.contains("A2DP") ||
                    clean == "BT" -> BLUETOOTH_AUDIO

                clean.contains("USB") -> USB_AUDIO

                clean.contains("WIRED") ||
                    clean.contains("ANALOG") ||
                    clean.contains("HEADPHONE") ||
                    clean.contains("3.5MM") -> WIRED_HEADSET

                else -> BUILTIN_MIC
            }
        }
    }
}

data class AudioRouteHapticState(
    val activeRouteKind: AudioRouteHapticKind = AudioRouteHapticKind.BUILTIN_MIC,
    val routeDeltaMs: Int = AudioStateMediator.ROUTE_DELTA_BUILTIN_OR_WIRED_MS,
    val baseDeviceOffsetMs: Int = com.example.haptics.HapticLightConfig.DEFAULT_AUDIO_SYNC_OFFSET_MS,
    val effectiveTotalOffsetMs: Int = com.example.haptics.HapticLightConfig.DEFAULT_AUDIO_SYNC_OFFSET_MS,
    val routeSwitchCount: Int = 0,
    val lastTransitionSource: String = "init",
    val updatedAtMs: Long = System.currentTimeMillis()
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
    const val CONVERSATIONAL_VAD_SILENCE_MS = 1800L
    const val CONVERSATIONAL_POST_TTS_REARM_DEBOUNCE_MS = 450L
    const val MIN_AUDIO_FOCUS_HOLD_BEFORE_ABANDON_MS = 100L
    const val TTS_NORMAL_VOLUME_MULTIPLIER = 1.0f
    const val TTS_BOOST_3DB_MULTIPLIER = 1.4125376f
    const val TTS_BOOST_3DB_MILLIBELS = 300
    const val MAX_TRANSIENT_RECOVERY_ATTEMPTS = 3
    const val INITIAL_RECOVERY_BACKOFF_MS = 500L
    const val MAX_RECOVERY_BACKOFF_MS = 4000L

    // Canonical v74.0 Audio-Route Haptic Latency Compensation Constants
    const val ROUTE_DELTA_BUILTIN_OR_WIRED_MS = 0
    const val ROUTE_DELTA_USB_AUDIO_MS = 25
    const val ROUTE_DELTA_BLUETOOTH_AUDIO_MS = 85
    const val MIN_HAPTIC_TOTAL_OFFSET_MS = -100
    const val MAX_HAPTIC_TOTAL_OFFSET_MS = 300

    private val alertIdSeq = AtomicLong(0L)
    private val leaseTokenSeq = AtomicLong(0L)
    private val playbackLock = Any()
    private val settleLock = Any()
    private val focusMutexLock = Any()

    private val deferredQueue = DeferredAudibleQueue(ttlMs = DEFERRED_ALERT_TTL_MS)

    @Volatile
    private var clockMsProvider: () -> Long = { System.currentTimeMillis() }

    @Volatile
    private var elapsedRealtimeMsProvider: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    @Volatile
    private var exclusiveAudioFocusAcquiredElapsedMs: Long = -1L

    @Volatile
    var audioFocusAbandonRejectedRapidCycleCount: Int = 0
        private set

    @Volatile
    private var settleDispatcher: CoroutineDispatcher = Dispatchers.Default

    @Volatile
    private var settleScope: CoroutineScope = CoroutineScope(SupervisorJob() + settleDispatcher)

    @Volatile
    private var idleSettleFlushJob: Job? = null

    @Volatile
    private var consolidatedChimeOverride: ((List<DeferredAudibleAlert>) -> Unit)? = null

    @Volatile
    private var voiceRecoveryJob: Job? = null

    @Volatile
    private var autoResetBackoffBaseMs: Long = INITIAL_RECOVERY_BACKOFF_MS

    @Volatile
    private var voiceSessionSyncHook: ((forceLowPowerOverride: Boolean, reason: String) -> VoiceSessionState?)? = null

    @Volatile
    private var voiceRecoveryAttemptHook: ((attempt: Int, errorLabel: String) -> Boolean)? = null

    @Volatile
    private var voiceSettleToIdleHook: ((reason: String) -> Unit)? = null

    private val _voiceSessionState = MutableStateFlow(VoiceSessionState.IDLE)
    val voiceSessionState: StateFlow<VoiceSessionState> = _voiceSessionState.asStateFlow()

    @Volatile
    var lastVoiceStateTransitionSource: String = ""
        private set

    private val _voiceActivityState = MutableStateFlow(VoiceActivityState.IDLE)
    val voiceActivityState: StateFlow<VoiceActivityState> = _voiceActivityState.asStateFlow()

    private val _voiceSessionRecoveryState = MutableStateFlow(VoiceSessionRecoveryState())
    val voiceSessionRecoveryState: StateFlow<VoiceSessionRecoveryState> = _voiceSessionRecoveryState.asStateFlow()

    private val _ttsVolumeBoostEnabled = MutableStateFlow(false)
    val ttsVolumeBoostEnabled: StateFlow<Boolean> = _ttsVolumeBoostEnabled.asStateFlow()

    private val _baseTtsOutputVolume = MutableStateFlow(1.0f)
    val baseTtsOutputVolume: StateFlow<Float> = _baseTtsOutputVolume.asStateFlow()

    private val _effectiveTtsOutputVolume = MutableStateFlow(1.0f)
    val effectiveTtsOutputVolume: StateFlow<Float> = _effectiveTtsOutputVolume.asStateFlow()

    private val _ttsOutputGainMillibels = MutableStateFlow(0)
    val ttsOutputGainMillibels: StateFlow<Int> = _ttsOutputGainMillibels.asStateFlow()

    private val _hardwareEffectsStatus = MutableStateFlow(HardwareAudioEffectsStatus())
    val hardwareEffectsStatus: StateFlow<HardwareAudioEffectsStatus> = _hardwareEffectsStatus.asStateFlow()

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

    fun updateHardwareEffectsStatus(
        aecAvailable: Boolean,
        aecActive: Boolean,
        nsAvailable: Boolean,
        nsActive: Boolean,
        audioSessionId: Int = -1
    ) {
        _hardwareEffectsStatus.value = HardwareAudioEffectsStatus(
            aecAvailable = aecAvailable,
            aecActive = aecActive,
            nsAvailable = nsAvailable,
            nsActive = nsActive,
            audioSessionId = audioSessionId,
            updatedAtMs = clockMsProvider()
        )
    }

    fun recordExclusiveAudioFocusAcquired(nowElapsedMs: Long = elapsedRealtimeMsProvider()) {
        synchronized(focusMutexLock) {
            if (exclusiveAudioFocusAcquiredElapsedMs < 0L) {
                exclusiveAudioFocusAcquiredElapsedMs = nowElapsedMs
            }
            _hasPassiveOrActiveAudioFocus.value = true
        }
    }

    fun canAbandonExclusiveAudioFocus(
        reason: String = "explicit_stop",
        forceStopOrCall: Boolean = false,
        nowElapsedMs: Long = elapsedRealtimeMsProvider()
    ): Boolean {
        synchronized(focusMutexLock) {
            if (forceStopOrCall ||
                reason.contains("phone_call", ignoreCase = true) ||
                reason.contains("audiofocus_loss", ignoreCase = true) ||
                reason.contains("service_destroy", ignoreCase = true) ||
                reason.contains("stop_voice_service", ignoreCase = true)
            ) {
                return true
            }
            val acquiredAt = exclusiveAudioFocusAcquiredElapsedMs
            if (acquiredAt >= 0L) {
                val heldMs = (nowElapsedMs - acquiredAt).coerceAtLeast(0L)
                if (heldMs < MIN_AUDIO_FOCUS_HOLD_BEFORE_ABANDON_MS) {
                    audioFocusAbandonRejectedRapidCycleCount++
                    return false
                }
            }
            if (_voiceSessionState.value != VoiceSessionState.IDLE) {
                return false
            }
            return true
        }
    }

    fun recordExclusiveAudioFocusAbandoned() {
        synchronized(focusMutexLock) {
            exclusiveAudioFocusAcquiredElapsedMs = -1L
            _hasPassiveOrActiveAudioFocus.value = false
        }
    }

    @Volatile
    private var syncedHapticPulseJob: Job? = null

    @Volatile
    var lastScheduledHapticSyncOffsetMs: Int = 0
        private set

    private val syncedHapticSeq = AtomicLong(0L)

    fun getSyncedHapticDispatchCount(): Long = syncedHapticSeq.get()

    private val _audioRouteHapticState = MutableStateFlow(AudioRouteHapticState())
    val audioRouteHapticState: StateFlow<AudioRouteHapticState> = _audioRouteHapticState.asStateFlow()

    /**
     * Computes the total route-compensated wake-word haptic offset:
     * `(baseDeviceOffsetMs + routeKind.defaultDeltaMs).coerceIn(-100, 300)`.
     */
    fun computeEffectiveHapticSyncOffsetMs(
        baseDeviceOffsetMs: Int,
        routeKind: AudioRouteHapticKind = _audioRouteHapticState.value.activeRouteKind
    ): Int {
        return (baseDeviceOffsetMs + routeKind.defaultDeltaMs)
            .coerceIn(MIN_HAPTIC_TOTAL_OFFSET_MS, MAX_HAPTIC_TOTAL_OFFSET_MS)
    }

    /**
     * Updates the active audio route kind (`BUILTIN_MIC`, `WIRED_HEADSET`, `USB_AUDIO`,
     * or `BLUETOOTH_AUDIO`), recalculates the route-compensated haptic sync offset (`-100..300ms`),
     * and logs `AUDIO_ROUTE_HAPTIC_OFFSET_SWITCH` into the `[SR-Trace]` Ring Buffer.
     */
    fun onAudioRouteChanged(
        routeKind: AudioRouteHapticKind,
        baseDeviceOffsetMs: Int? = null,
        source: String = "audio_route_monitor",
        emitBanner: Boolean = false
    ): AudioRouteHapticState {
        val nowMs = clockMsProvider()
        val resolvedBase = (baseDeviceOffsetMs
            ?: com.example.haptics.HapticLightPreferenceRepository.configState.value.hapticAudioSyncOffsetMs)
            .coerceIn(MIN_HAPTIC_TOTAL_OFFSET_MS, MAX_HAPTIC_TOTAL_OFFSET_MS)
        val effectiveTotal = computeEffectiveHapticSyncOffsetMs(resolvedBase, routeKind)
        val previous = _audioRouteHapticState.value
        val didSwitch = previous.activeRouteKind != routeKind || previous.routeSwitchCount == 0
        val nextCount = if (didSwitch) previous.routeSwitchCount + 1 else previous.routeSwitchCount
        val nextState = AudioRouteHapticState(
            activeRouteKind = routeKind,
            routeDeltaMs = routeKind.defaultDeltaMs,
            baseDeviceOffsetMs = resolvedBase,
            effectiveTotalOffsetMs = effectiveTotal,
            routeSwitchCount = nextCount,
            lastTransitionSource = source,
            updatedAtMs = nowMs
        )
        _audioRouteHapticState.value = nextState
        if (didSwitch) {
            runCatching {
                com.example.util.VoiceCrashlyticsMonitor.logVoiceBreadcrumb(
                    stage = "AUDIO_ROUTE_HAPTIC_OFFSET_SWITCH",
                    details = "route=${routeKind.id} deltaMs=${routeKind.defaultDeltaMs} baseMs=$resolvedBase totalMs=$effectiveTotal source=$source"
                )
            }
            if (emitBanner) {
                val deltaSign = if (routeKind.defaultDeltaMs >= 0) "+${routeKind.defaultDeltaMs}" else "${routeKind.defaultDeltaMs}"
                emitVisualAlert(
                    title = "Audio Route Haptic Sync",
                    message = "${routeKind.displayLabel} ($deltaSign ms • Total ${effectiveTotal}ms)",
                    category = "AUDIO_ROUTE_HAPTIC_SYNC",
                    visualHapticOnly = true
                )
            }
        }
        return nextState
    }

    /**
     * Convenience entry point mapping an Android [android.media.AudioDeviceInfo] `type` integer
     * onto the canonical [AudioRouteHapticKind] latency table (`0ms` / `+25ms` / `+85ms`).
     */
    fun onAudioDeviceTypeChanged(
        audioDeviceType: Int,
        baseDeviceOffsetMs: Int? = null,
        source: String = "audio_device_info",
        emitBanner: Boolean = false
    ): AudioRouteHapticState {
        val mappedKind = AudioRouteHapticKind.fromAudioDeviceType(audioDeviceType)
        return onAudioRouteChanged(
            routeKind = mappedKind,
            baseDeviceOffsetMs = baseDeviceOffsetMs,
            source = "$source:type=$audioDeviceType",
            emitBanner = emitBanner
        )
    }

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
                MIN_HAPTIC_TOTAL_OFFSET_MS,
                MAX_HAPTIC_TOTAL_OFFSET_MS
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
     * using the active device-specific [com.example.haptics.DeviceHapticOffsetProfile] plus canonical
     * [AudioRouteHapticKind] compensation (`0ms` built-in/wired, `+25ms` USB-C, `+85ms` Bluetooth/BLE/A2DP).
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
        val baseDeviceOffset = config.resolveEffectiveWakeOffsetMs(hwTarget.name)
        val resolvedTotalOffset = offsetMsOverride
            ?: computeEffectiveHapticSyncOffsetMs(baseDeviceOffset, _audioRouteHapticState.value.activeRouteKind)
        return scheduleSyncedHapticPulse(offsetMsOverride = resolvedTotalOffset) { appliedOffset ->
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
    private var isHandsFreeLoopArmed: Boolean = false

    @Volatile
    private var pauseHandsFreeForPlaybackHook: ((String) -> Unit)? = null

    @Volatile
    private var resumeHandsFreeAfterPlaybackHook: ((String) -> Unit)? = null

    private fun isHandsFreeChimeSuppressionActive(): Boolean =
        isHandsFreeLoopArmed || isHandsFreeActiveProvider()

    fun setHandsFreeAutoLoopArmed(armed: Boolean) {
        val nowMs = clockMsProvider()
        synchronized(settleLock) {
            isHandsFreeLoopArmed = armed
            val gateLocked = _disciplineState.value.isNonAuditoryNavigationGateActive
            val suppressForHandsFree = armed || isHandsFreeActiveProvider()
            _disciplineState.update { current ->
                current.copy(
                    isVisualHapticOnlyMode = current.voiceActivityState.isAudioGated || gateLocked || suppressForHandsFree,
                    updatedAtMs = nowMs
                )
            }
            if (suppressForHandsFree || _voiceActivityState.value != VoiceActivityState.IDLE || gateLocked) {
                idleSettleFlushJob?.cancel()
                idleSettleFlushJob = null
            } else if (deferredQueue.size() > 0) {
                scheduleIdleSettleFlushLocked()
            }
        }
    }

    fun notifyHandsFreeStoppedForDeferredChimeCheck() {
        setHandsFreeAutoLoopArmed(false)
    }

    fun configureForTest(
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        clockMs: () -> Long = { System.currentTimeMillis() },
        elapsedRealtimeMs: () -> Long = { clockMs() },
        onConsolidatedChime: ((List<DeferredAudibleAlert>) -> Unit)? = null
    ) {
        synchronized(settleLock) {
            idleSettleFlushJob?.cancel()
            idleSettleFlushJob = null
            settleDispatcher = dispatcher
            settleScope = CoroutineScope(SupervisorJob() + dispatcher)
            clockMsProvider = clockMs
            elapsedRealtimeMsProvider = elapsedRealtimeMs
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

    /**
     * Updates the `+3 dB TTS Volume Boost` state in [AudioStateMediator], recalculating
     * [effectiveTtsOutputVolume] (`base * 1.4125f`) and [ttsOutputGainMillibels] (`300 mB`).
     */
    fun setTtsVolumeBoostEnabled(enabled: Boolean, source: String = "settings") {
        val nowMs = clockMsProvider()
        synchronized(settleLock) {
            _ttsVolumeBoostEnabled.value = enabled
            recomputeEffectiveTtsOutputLocked(nowMs)
        }
        lastVoiceStateTransitionSource = "tts_boost_${enabled}:$source"
    }

    /**
     * Updates the base TTS output volume (`0.0f..1.0f`) in [AudioStateMediator] and applies
     * the active `+3 dB` multiplier if enabled.
     */
    fun setBaseTtsOutputVolume(volume: Float, source: String = "settings") {
        val clamped = if (volume.isNaN()) 1.0f else volume.coerceIn(0f, 1f)
        val nowMs = clockMsProvider()
        synchronized(settleLock) {
            _baseTtsOutputVolume.value = clamped
            recomputeEffectiveTtsOutputLocked(nowMs)
        }
        lastVoiceStateTransitionSource = "tts_base_volume_${clamped}:$source"
    }

    /**
     * Returns the linear track volume (`0.0f..1.0f`) adjusted by the `+3 dB` boost multiplier
     * (paired with [ttsOutputGainMillibels] `LoudnessEnhancer` for hardware headroom above `1.0f`).
     */
    fun resolveTrackOutputVolume(): Float = _effectiveTtsOutputVolume.value.coerceIn(0f, 1f)

    private fun recomputeEffectiveTtsOutputLocked(nowMs: Long) {
        val base = _baseTtsOutputVolume.value.coerceIn(0f, 1f)
        val boosted = _ttsVolumeBoostEnabled.value
        val multiplier = if (boosted) TTS_BOOST_3DB_MULTIPLIER else TTS_NORMAL_VOLUME_MULTIPLIER
        val effective = (base * multiplier).coerceIn(0f, TTS_BOOST_3DB_MULTIPLIER)
        val gainMb = if (boosted) TTS_BOOST_3DB_MILLIBELS else 0
        _effectiveTtsOutputVolume.value = effective
        _ttsOutputGainMillibels.value = gainMb
        _disciplineState.update { current ->
            current.copy(
                baseTtsVolume = base,
                isTtsVolumeBoost3DbEnabled = boosted,
                effectiveTtsOutputVolume = effective,
                ttsOutputGainMillibels = gainMb,
                updatedAtMs = nowMs
            )
        }
    }

    fun registerVoiceSessionSyncHook(
        onResync: (forceLowPowerOverride: Boolean, reason: String) -> VoiceSessionState?
    ) {
        synchronized(settleLock) {
            voiceSessionSyncHook = onResync
        }
    }

    fun registerVoiceSessionAutoResetHooks(
        onAttemptRecovery: (attempt: Int, errorLabel: String) -> Boolean,
        onSettleToIdle: (reason: String) -> Unit
    ) {
        synchronized(settleLock) {
            voiceRecoveryAttemptHook = onAttemptRecovery
            voiceSettleToIdleHook = onSettleToIdle
        }
    }

    fun setAutoResetBackoffBaseMsForTest(baseMs: Long) {
        synchronized(settleLock) {
            autoResetBackoffBaseMs = baseMs.coerceAtLeast(1L)
        }
    }

    fun computeExponentialBackoffMs(attempt: Int): Long {
        val safeAttempt = attempt.coerceIn(1, 10)
        val base = autoResetBackoffBaseMs.coerceAtLeast(1L)
        val multiplier = 1L shl (safeAttempt - 1)
        return (base * multiplier).coerceAtMost(MAX_RECOVERY_BACKOFF_MS)
    }

    /**
     * Forces a manual synchronization of [voiceSessionState] and [voiceActivityState] with the
     * active voice runtime (especially useful during Low Power `<15%` mode override), clearing
     * stale transient error recovery states.
     */
    fun resyncVoiceSessionState(
        forceLowPowerOverride: Boolean = false,
        reason: String = "manual_flush_sync"
    ): VoiceSessionSyncResult {
        val previous = _voiceSessionState.value
        val nowMs = clockMsProvider()
        val hadRecoveryState: Boolean
        val syncHook: ((Boolean, String) -> VoiceSessionState?)?
        synchronized(settleLock) {
            voiceRecoveryJob?.cancel()
            voiceRecoveryJob = null
            val prevRecovery = _voiceSessionRecoveryState.value
            hadRecoveryState = prevRecovery.phase != VoiceSessionRecoveryPhase.HEALTHY || prevRecovery.attempt > 0
            _voiceSessionRecoveryState.value = prevRecovery.copy(
                phase = VoiceSessionRecoveryPhase.HEALTHY,
                attempt = 0,
                nextBackoffMs = 0L,
                lastErrorLabel = null,
                lastSettledReason = "manual_sync:$reason",
                updatedAtMs = nowMs
            )
            _disciplineState.update { current ->
                current.copy(
                    voiceSessionRecoveryPhase = VoiceSessionRecoveryPhase.HEALTHY,
                    updatedAtMs = nowMs
                )
            }
            syncHook = voiceSessionSyncHook
        }

        val resolvedState = runCatching {
            syncHook?.invoke(forceLowPowerOverride, reason)
        }.getOrNull() ?: _voiceActivityState.value.toVoiceSessionState()

        updateVoiceSessionState(
            newState = resolvedState,
            source = "manual_resync:$reason",
            isDictating = _voiceActivityState.value == VoiceActivityState.DICTATING
        )
        runCatching {
            com.example.data.firebase.VoiceSessionSnapshotStore.captureFromLiveRuntime(
                markPending = true,
                nowMs = nowMs
            )
            com.example.sync.BackgroundChargingFlushWorker.notifyLocalPendingDataChanged(
                reason = "voice_session_resync:$reason"
            )
        }
        val summary = buildString {
            append("Voice Session synchronized (${previous.displayLabel} -> ${resolvedState.displayLabel})")
            if (forceLowPowerOverride) {
                append(" with Low Power override")
            }
            if (hadRecoveryState) {
                append("; transient errors cleared")
            }
        }
        return VoiceSessionSyncResult(
            synchronizedState = resolvedState,
            previousState = previous,
            clearedTransientErrors = hadRecoveryState,
            lowPowerOverrideActive = forceLowPowerOverride,
            summary = summary
        )
    }

    /**
     * Auto-reset state machine entry point for transient voice session errors.
     * Attempts exponential-backoff recovery up to [MAX_TRANSIENT_RECOVERY_ATTEMPTS] times,
     * and settles safely to [VoiceSessionState.IDLE] if unrecoverable or retries exhaust.
     */
    fun reportTransientVoiceError(
        errorLabel: String,
        isRecoverable: Boolean = true,
        source: String = "voice_pipeline"
    ): VoiceSessionRecoveryState {
        val nowMs = clockMsProvider()
        val cleanError = errorLabel.ifBlank { "TRANSIENT_VOICE_ERROR" }
        var shouldSettleImmediately = false
        var attemptHookToRun: ((Int, String) -> Boolean)? = null
        var scheduledAttempt = 0
        var scheduledBackoff = 0L
        val snapshot: VoiceSessionRecoveryState

        synchronized(settleLock) {
            voiceRecoveryJob?.cancel()
            voiceRecoveryJob = null
            val current = _voiceSessionRecoveryState.value
            if (!isRecoverable || current.attempt >= current.maxAttempts) {
                shouldSettleImmediately = true
                snapshot = current.copy(
                    phase = VoiceSessionRecoveryPhase.SETTLED_IDLE,
                    attempt = 0,
                    lastErrorLabel = cleanError,
                    nextBackoffMs = 0L,
                    totalAutoResets = current.totalAutoResets + 1,
                    lastSettledReason = if (!isRecoverable) {
                        "unrecoverable:$cleanError"
                    } else {
                        "max_retries_exhausted:$cleanError"
                    },
                    updatedAtMs = nowMs
                )
                _voiceSessionRecoveryState.value = snapshot
                _disciplineState.update {
                    it.copy(
                        voiceSessionRecoveryPhase = VoiceSessionRecoveryPhase.SETTLED_IDLE,
                        updatedAtMs = nowMs
                    )
                }
            } else {
                scheduledAttempt = current.attempt + 1
                scheduledBackoff = computeExponentialBackoffMs(scheduledAttempt)
                attemptHookToRun = voiceRecoveryAttemptHook
                snapshot = current.copy(
                    phase = VoiceSessionRecoveryPhase.RECOVERING,
                    attempt = scheduledAttempt,
                    lastErrorLabel = cleanError,
                    nextBackoffMs = scheduledBackoff,
                    updatedAtMs = nowMs
                )
                _voiceSessionRecoveryState.value = snapshot
                _disciplineState.update {
                    it.copy(
                        voiceSessionRecoveryPhase = VoiceSessionRecoveryPhase.RECOVERING,
                        updatedAtMs = nowMs
                    )
                }
            }
        }

        if (shouldSettleImmediately) {
            settleVoiceSessionToIdleSafely(
                reason = snapshot.lastSettledReason ?: "auto_reset_settled_idle",
                errorLabel = cleanError
            )
            return _voiceSessionRecoveryState.value
        }

        updateVoiceActivityState(
            newState = VoiceActivityState.RECONNECTING,
            source = "auto_reset_attempt_${scheduledAttempt}:$cleanError:$source"
        )

        synchronized(settleLock) {
            lateinit var launchedRecoveryJob: Job
            launchedRecoveryJob = settleScope.launch {
                delay(scheduledBackoff)
                val stillActive = synchronized(settleLock) {
                    voiceRecoveryJob === launchedRecoveryJob &&
                        _voiceSessionRecoveryState.value.phase == VoiceSessionRecoveryPhase.RECOVERING
                }
                if (!stillActive) return@launch
                val recoveredOrArmed = runCatching {
                    attemptHookToRun?.invoke(scheduledAttempt, cleanError) ?: false
                }.getOrDefault(false)
                if (!recoveredOrArmed) {
                    settleVoiceSessionToIdleSafely(
                        reason = "auto_reset_hook_unavailable_or_blocked:$cleanError",
                        errorLabel = cleanError
                    )
                }
            }
            voiceRecoveryJob = launchedRecoveryJob
        }
        return snapshot
    }

    /**
     * Marks the voice session state machine healthy again after a recovery retry succeeds.
     */
    fun notifyVoiceSessionRecovered(source: String = "ready") {
        val nowMs = clockMsProvider()
        synchronized(settleLock) {
            voiceRecoveryJob?.cancel()
            voiceRecoveryJob = null
            val current = _voiceSessionRecoveryState.value
            val wasRecoveringOrSettled = current.phase != VoiceSessionRecoveryPhase.HEALTHY || current.attempt > 0
            if (wasRecoveringOrSettled) {
                _voiceSessionRecoveryState.value = current.copy(
                    phase = VoiceSessionRecoveryPhase.HEALTHY,
                    attempt = 0,
                    nextBackoffMs = 0L,
                    lastErrorLabel = null,
                    totalAutoResets = if (current.phase == VoiceSessionRecoveryPhase.RECOVERING) {
                        current.totalAutoResets + 1
                    } else {
                        current.totalAutoResets
                    },
                    lastSettledReason = "recovered:$source",
                    updatedAtMs = nowMs
                )
            }
            _disciplineState.update {
                it.copy(
                    voiceSessionRecoveryPhase = VoiceSessionRecoveryPhase.HEALTHY,
                    updatedAtMs = nowMs
                )
            }
        }
    }

    /**
     * Safely settles the voice session state machine back to [VoiceSessionState.IDLE],
     * releasing mic ownership and resetting transient recovery counters.
     */
    fun settleVoiceSessionToIdleSafely(
        reason: String = "auto_reset_idle",
        errorLabel: String? = null
    ) {
        val nowMs = clockMsProvider()
        val settleHook: ((String) -> Unit)?
        synchronized(settleLock) {
            voiceRecoveryJob?.cancel()
            voiceRecoveryJob = null
            settleHook = voiceSettleToIdleHook
            val current = _voiceSessionRecoveryState.value
            val nextTotal = if (current.phase == VoiceSessionRecoveryPhase.RECOVERING) {
                current.totalAutoResets + 1
            } else {
                current.totalAutoResets
            }
            _voiceSessionRecoveryState.value = current.copy(
                phase = VoiceSessionRecoveryPhase.SETTLED_IDLE,
                attempt = 0,
                nextBackoffMs = 0L,
                lastErrorLabel = errorLabel ?: current.lastErrorLabel,
                totalAutoResets = nextTotal,
                lastSettledReason = reason,
                updatedAtMs = nowMs
            )
            _disciplineState.update {
                it.copy(
                    voiceSessionRecoveryPhase = VoiceSessionRecoveryPhase.SETTLED_IDLE,
                    updatedAtMs = nowMs
                )
            }
        }
        updateMicOwner(VoiceMicOwner.NONE)
        updateVoiceSessionState(VoiceSessionState.IDLE, source = "auto_reset_settle:$reason")
        runCatching { settleHook?.invoke(reason) }
        emitVisualAlert(
            title = "Voice Session Auto-Reset",
            message = if (!errorLabel.isNullOrBlank()) {
                "Recovered safely to Idle after $errorLabel"
            } else {
                "Voice session reset safely to Idle"
            },
            category = "VOICE_AUTO_RESET",
            visualHapticOnly = true
        )
    }

    fun updateVoiceSessionState(
        newState: VoiceSessionState,
        source: String = "",
        isDictating: Boolean = false
    ) {
        synchronized(settleLock) {
            _voiceSessionState.value = newState
        }
        val mappedActivity = VoiceActivityState.fromVoiceSessionState(newState, isDictating = isDictating)
        updateVoiceActivityState(mappedActivity, source)
    }

    fun updateVoiceActivityState(
        newState: VoiceActivityState,
        source: String = ""
    ) {
        val nowMs = clockMsProvider()
        val previousState: VoiceActivityState
        synchronized(settleLock) {
            previousState = _voiceActivityState.value
            lastVoiceStateTransitionSource = source
            _voiceActivityState.value = newState
            _voiceSessionState.value = newState.toVoiceSessionState()
            val gateLocked = _disciplineState.value.isNonAuditoryNavigationGateActive
            val suppressForHandsFree = isHandsFreeChimeSuppressionActive()
            _disciplineState.update { current ->
                current.copy(
                    voiceActivityState = newState,
                    isVisualHapticOnlyMode = newState.isAudioGated || gateLocked || suppressForHandsFree,
                    deferredAudibleCount = deferredQueue.size(),
                    updatedAtMs = nowMs
                )
            }
            if (newState != VoiceActivityState.IDLE || gateLocked || suppressForHandsFree) {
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
            runCatching {
                com.example.data.firebase.VoiceSessionSnapshotStore.captureFromLiveRuntime(
                    markPending = true,
                    nowMs = nowMs
                )
                com.example.sync.BackgroundChargingFlushWorker.notifyLocalPendingDataChanged(
                    reason = "voice_session_transition:${newState.name}"
                )
            }
        }
    }

    fun setNonAuditoryNavigationGateActive(active: Boolean) {
        val nowMs = clockMsProvider()
        synchronized(settleLock) {
            val current = _disciplineState.value
            val suppressForHandsFree = isHandsFreeChimeSuppressionActive()
            if (current.isNonAuditoryNavigationGateActive != active) {
                _disciplineState.update { state ->
                    state.copy(
                        isNonAuditoryNavigationGateActive = active,
                        isVisualHapticOnlyMode = state.voiceActivityState.isAudioGated || active || suppressForHandsFree,
                        updatedAtMs = nowMs
                    )
                }
            }
            if (active || _voiceActivityState.value != VoiceActivityState.IDLE || suppressForHandsFree) {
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
        return state.isAudioGated ||
            _disciplineState.value.isNonAuditoryNavigationGateActive ||
            isHandsFreeChimeSuppressionActive()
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
        if (deferredQueue.size() <= 0 || isHandsFreeChimeSuppressionActive()) {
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
                    _disciplineState.value.isNonAuditoryNavigationGateActive ||
                    isHandsFreeChimeSuppressionActive()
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
            voiceRecoveryJob?.cancel()
            voiceRecoveryJob = null
            syncedHapticPulseJob?.cancel()
            syncedHapticPulseJob = null
            lastScheduledHapticSyncOffsetMs = 0
            syncedHapticSeq.set(0L)
            deferredQueue.clear()
            clockMsProvider = { System.currentTimeMillis() }
            elapsedRealtimeMsProvider = { android.os.SystemClock.elapsedRealtime() }
            settleDispatcher = Dispatchers.Default
            settleScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            consolidatedChimeOverride = null
            autoResetBackoffBaseMs = INITIAL_RECOVERY_BACKOFF_MS
            voiceSessionSyncHook = null
            voiceRecoveryAttemptHook = null
            voiceSettleToIdleHook = null
        }
        synchronized(focusMutexLock) {
            exclusiveAudioFocusAcquiredElapsedMs = -1L
            audioFocusAbandonRejectedRapidCycleCount = 0
        }
        synchronized(playbackLock) {
            activeLeaseToken = null
            handsFreePausedByLease = false
            isHandsFreeActiveProvider = { false }
            isHandsFreeLoopArmed = false
            pauseHandsFreeForPlaybackHook = null
            resumeHandsFreeAfterPlaybackHook = null
        }
        lastVoiceStateTransitionSource = ""
        _voiceSessionState.value = VoiceSessionState.IDLE
        _voiceActivityState.value = VoiceActivityState.IDLE
        _voiceSessionRecoveryState.value = VoiceSessionRecoveryState()
        _ttsVolumeBoostEnabled.value = false
        _baseTtsOutputVolume.value = 1.0f
        _effectiveTtsOutputVolume.value = 1.0f
        _ttsOutputGainMillibels.value = 0
        _hardwareEffectsStatus.value = HardwareAudioEffectsStatus()
        _micOwner.value = VoiceMicOwner.NONE
        _hasPassiveOrActiveAudioFocus.value = false
        _audioRouteHapticState.value = AudioRouteHapticState()
        _disciplineState.value = AudioDisciplineState()
        _inAppVisualAlert.value = null
    }
}
