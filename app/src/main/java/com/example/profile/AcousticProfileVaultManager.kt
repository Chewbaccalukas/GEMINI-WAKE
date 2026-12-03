package com.example.profile

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.util.AppSettingsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.exp

/**
 * Thread-safe singleton managing the Per-Device 4-Slot Acoustic Profile Vault,
 * Asymmetrical 20th-Percentile (`P20`) Rolling RMS 3-Zone Auto-Swap Engine,
 * Mode-Tagged Diagnostic Ring Buffer, and Timed `3.5s` Wake-Up Cue Card state.
 *
 * CRITICAL INVARIANT: Never opens an `AudioRecord` stream—attaches strictly as a read-only
 * observer on the existing Singleton RMS amplitude pipeline.
 */
object AcousticProfileVaultManager {
    const val MAX_RING_BUFFER_ENTRIES = 120
    private const val ROLLING_WINDOW_MAX_SAMPLES = 60

    private fun vaultPrefKey(target: HardwareTargetKey) =
        stringPreferencesKey("acoustic_vault_v581_${target.name}")
    private val KEY_DIAGNOSTICS_RING = stringPreferencesKey("acoustic_mode_diagnostics_ring_v581")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val bannerEventCounter = AtomicLong(1L)
    private val diagnosticIdCounter = AtomicLong(1L)
    private val cueCardEventCounter = AtomicLong(1L)

    private val vaultsByHardware = LinkedHashMap<HardwareTargetKey, DeviceAcousticVault>().apply {
        HardwareTargetKey.entries.forEach { put(it, AcousticVaultDefaults.defaultVaultFor(it)) }
    }

    private val _activeVault = MutableStateFlow(
        AcousticVaultDefaults.defaultVaultFor(HardwareTargetKey.detectFromBuild())
    )
    val activeVault: StateFlow<DeviceAcousticVault> = _activeVault.asStateFlow()

    private val _liveTelemetry = MutableStateFlow(LiveAcousticTelemetrySnapshot())
    val liveTelemetry: StateFlow<LiveAcousticTelemetrySnapshot> = _liveTelemetry.asStateFlow()

    private val _inChatWarningBanner = MutableStateFlow<InChatAcousticWarningBannerState?>(null)
    val inChatWarningBanner: StateFlow<InChatAcousticWarningBannerState?> = _inChatWarningBanner.asStateFlow()

    private val _diagnosticEntries = MutableStateFlow<List<ModeTaggedDiagnosticEntry>>(emptyList())
    val diagnosticEntries: StateFlow<List<ModeTaggedDiagnosticEntry>> = _diagnosticEntries.asStateFlow()

    private val _phraseUsageStats = MutableStateFlow<Map<String, PhraseModeUsageStat>>(emptyMap())
    val phraseUsageStats: StateFlow<Map<String, PhraseModeUsageStat>> = _phraseUsageStats.asStateFlow()

    private val _timedWakeCueCard = MutableStateFlow<TimedWakeCueCardState?>(null)
    val timedWakeCueCard: StateFlow<TimedWakeCueCardState?> = _timedWakeCueCard.asStateFlow()

    @Volatile
    private var initialized = false
    @Volatile
    var isChatSessionActive: Boolean = false
        private set

    @Volatile
    var isManuallyDismissedBySession: Boolean = false
        private set

    private val rollingWindowEqDb = ArrayDeque<Float>(ROLLING_WINDOW_MAX_SAMPLES)
    private var lastRmsSampleTimestampMs: Long = 0L
    private var smoothedP20EqDb: Float = 30.0f
    private var peakDecayEqDb: Float = 30.0f
    private var crossBoundaryStartMs: Long = 0L
    private var quietInNoisyModeStartMs: Long = 0L
    private var lastManualPromptEpochMs: Long = -AcousticVaultDefaults.MANUAL_PROMPT_COOLDOWN_MS
    private var bannerAutoDismissJob: Job? = null
    private var timedCueCountdownJob: Job? = null
    private var diagnosticsFlushJob: Job? = null

    suspend fun ensureInitialized(context: Context) {
        if (initialized) return
        val appCtx = context.applicationContext ?: context
        HardwareProfileOptimizerAndSyncManager.ensureInitialized(appCtx)
        val prefs = appCtx.deviceProfilesDataStore.data
            .catch { emit(emptyPreferences()) }
            .first()
        val currentTarget = HardwareProfileOptimizerAndSyncManager.activeEnvelope.value.hardwareKey
        val (loadedEntries, loadedStats) = AcousticVaultJsonCodec.decodeDiagnosticsSafely(prefs[KEY_DIAGNOSTICS_RING])

        synchronized(lock) {
            HardwareTargetKey.entries.forEach { key ->
                vaultsByHardware[key] = AcousticVaultJsonCodec.decodeVaultSafely(prefs[vaultPrefKey(key)], key)
            }
            val active = vaultsByHardware[currentTarget] ?: AcousticVaultDefaults.defaultVaultFor(currentTarget)
            _activeVault.value = active
            _diagnosticEntries.value = loadedEntries
            _phraseUsageStats.value = loadedStats
            val maxId = loadedEntries.maxOfOrNull { it.id } ?: 0L
            diagnosticIdCounter.set(maxId + 1L)
            initialized = true
            refreshEffectiveTelemetryLocked(active)
        }
        applyEffectiveSlotToRuntimeSettings(appCtx)
    }

    fun onHardwareTargetChanged(context: Context?, target: HardwareTargetKey) {
        val active = synchronized(lock) {
            val v = vaultsByHardware[target] ?: AcousticVaultDefaults.defaultVaultFor(target)
            vaultsByHardware[target] = v
            _activeVault.value = v
            quietInNoisyModeStartMs = 0L
            crossBoundaryStartMs = 0L
            refreshEffectiveTelemetryLocked(v)
            v
        }
        if (context != null) {
            applyEffectiveSlotToRuntimeSettings(context.applicationContext)
            syncVaultSummaryIntoDeviceEnvelope(context.applicationContext, active)
        }
    }

    fun setChatSessionActive(active: Boolean) {
        isChatSessionActive = active
        if (!active) {
            isManuallyDismissedBySession = false
        }
    }

    /**
     * Converts SpeechRecognizer `0..10` RMS or raw PCM `dBFS` (`-90..0`) into room-equivalent dB SPL (`20..82 dB`).
     */
    fun mapToEquivalentRoomDb(rawValue: Float, isDbfsInput: Boolean): Float {
        if (!rawValue.isFinite()) return 28.0f
        return if (isDbfsInput) {
            // -72 dBFS -> ~24 dB eq (whisper quiet); -44 dBFS -> ~38 dB eq; -36 dBFS -> ~42 dB eq; -16 dBFS -> ~64 dB eq
            (68.0f + rawValue * 0.68f).coerceIn(20.0f, 84.0f)
        } else {
            // SpeechRecognizer 0..10f (or WakeWordVoiceService 0..35f scaled RMS)
            if (rawValue <= 10.5f) {
                (25.0f + rawValue * 4.8f).coerceIn(20.0f, 84.0f)
            } else {
                (24.0f + rawValue * 1.65f).coerceIn(20.0f, 84.0f)
            }
        }
    }

    /**
     * Pure deterministic Calibration Confidence scorer (`0.0f..1.0f`) based on sample duration,
     * baseline stability (variance), and speech-to-noise separation.
     */
    fun computeCalibrationConfidence(
        sampleDurationMs: Long,
        baselineStdDevDb: Float,
        snrSeparationDb: Float,
        impulseSpikeRatio: Float = 0f
    ): Float {
        if (sampleDurationMs < 600L || impulseSpikeRatio > 0.25f || !baselineStdDevDb.isFinite()) {
            return 0.25f
        }
        val durationScore = (sampleDurationMs.toFloat() / 1500f).coerceIn(0.30f, 1.0f)
        val stabilityScore = (1.0f - (baselineStdDevDb / 10.0f)).coerceIn(0.10f, 1.0f)
        val snrScore = (snrSeparationDb / 12.0f).coerceIn(0.35f, 1.0f)
        return (durationScore * 0.35f + stabilityScore * 0.40f + snrScore * 0.25f).coerceIn(0.0f, 1.0f)
    }

    /**
     * Selects one of the 4 isolated slots (`GENERAL`, `AUTO_QUIET`, `AUTO_NOISY`, `DEVELOPER`).
     * Selecting `GENERAL` or `DEVELOPER` explicitly locks against auto-swaps until an Auto slot
     * or `"Gemi, auto profile"` / `Silent Auto-Swap` re-arms auto-switching.
     */
    fun selectAcousticSlot(
        context: Context?,
        slot: AcousticProfileSlot,
        fromVoiceCommand: Boolean = false
    ): DeviceAcousticVault {
        val updated = synchronized(lock) {
            val cur = _activeVault.value
            val armAuto = when (slot) {
                AcousticProfileSlot.AUTO_QUIET, AcousticProfileSlot.AUTO_NOISY -> cur.silentAutoSwapEnabled
                AcousticProfileSlot.GENERAL, AcousticProfileSlot.DEVELOPER -> false
            }
            val next = cur.copy(
                activeSlot = slot,
                autoSwitchingArmed = armAuto
            ).sanitize()
            vaultsByHardware[next.hardwareKey] = next
            _activeVault.value = next
            quietInNoisyModeStartMs = 0L
            crossBoundaryStartMs = 0L
            refreshEffectiveTelemetryLocked(next)
            next
        }
        persistAndMirrorVault(context, updated, syncCloud = true)
        if (fromVoiceCommand) {
            recordDiagnosticInternal(
                slot = slot,
                eventType = ModeDiagnosticEventType.PHRASE_TRIGGERED,
                phrase = "voice_mode:${slot.name.lowercase(Locale.US)}",
                confidence = 1.0f,
                threshold = updated.configFor(slot).wakeSensitivity,
                detail = "Switched to ${slot.displayName} via voice command",
                context = context
            )
        }
        return updated
    }

    /**
     * Re-enables deadband auto-switching (`"Gemi, auto profile"` or UI toggle).
     */
    fun setSilentAutoSwapEnabled(
        context: Context?,
        enabled: Boolean,
        activateImmediateBandSlotIfVerified: Boolean = false
    ): DeviceAcousticVault {
        val updated = synchronized(lock) {
            val cur = _activeVault.value
            var nextSlot = cur.activeSlot
            if (enabled && activateImmediateBandSlotIfVerified && cur.isDualAutoConfidenceVerified()) {
                nextSlot = if (smoothedP20EqDb >= AcousticVaultDefaults.NOISY_LOWER_BOUND_EQ_DB) {
                    AcousticProfileSlot.AUTO_NOISY
                } else {
                    AcousticProfileSlot.AUTO_QUIET
                }
            }
            val next = cur.copy(
                activeSlot = nextSlot,
                silentAutoSwapEnabled = enabled,
                autoSwitchingArmed = enabled
            ).sanitize()
            vaultsByHardware[next.hardwareKey] = next
            _activeVault.value = next
            crossBoundaryStartMs = 0L
            refreshEffectiveTelemetryLocked(next)
            next
        }
        persistAndMirrorVault(context, updated, syncCloud = true)
        return updated
    }

    /**
     * Updates manual parameters strictly inside the `DEVELOPER` sandbox slot without ever touching
     * `GENERAL`, `AUTO_QUIET`, or `AUTO_NOISY`.
     */
    fun updateDeveloperSlotParameters(
        context: Context?,
        wakeSensitivity: Float? = null,
        rmsNoiseGateDb: Float? = null,
        snrDeltaDb: Float? = null,
        minFloorClampEqDb: Float? = null,
        maxFloorClampEqDb: Float? = null,
        silenceThresholdMs: Long? = null
    ): DeviceAcousticVault {
        val updated = synchronized(lock) {
            val cur = _activeVault.value
            val dev = cur.developerSlot
            val editedDev = dev.copy(
                slot = AcousticProfileSlot.DEVELOPER,
                wakeSensitivity = wakeSensitivity ?: dev.wakeSensitivity,
                rmsNoiseGateDb = rmsNoiseGateDb ?: dev.rmsNoiseGateDb,
                snrDeltaDb = snrDeltaDb ?: dev.snrDeltaDb,
                minFloorClampEqDb = minFloorClampEqDb ?: dev.minFloorClampEqDb,
                maxFloorClampEqDb = maxFloorClampEqDb ?: dev.maxFloorClampEqDb,
                silenceThresholdMs = silenceThresholdMs ?: dev.silenceThresholdMs,
                calibrationConfidence = 0.85f,
                lastCalibratedEpochMs = System.currentTimeMillis()
            ).sanitizeForSlot(cur.hardwareKey)
            val next = cur.copy(
                activeSlot = AcousticProfileSlot.DEVELOPER,
                autoSwitchingArmed = false,
                developerSlot = editedDev
            ).sanitize()
            vaultsByHardware[next.hardwareKey] = next
            _activeVault.value = next
            refreshEffectiveTelemetryLocked(next)
            next
        }
        persistAndMirrorVault(context, updated, syncCloud = false)
        return updated
    }

    /**
     * Copies `GENERAL`, `AUTO_QUIET`, or `AUTO_NOISY` into `DEVELOPER` as a starting template.
     */
    fun cloneTemplateIntoDeveloper(
        context: Context?,
        sourceSlot: AcousticProfileSlot
    ): DeviceAcousticVault {
        val updated = synchronized(lock) {
            val cur = _activeVault.value
            val template = cur.configFor(sourceSlot)
            val clonedDev = template.copy(
                slot = AcousticProfileSlot.DEVELOPER,
                calibrationConfidence = 0.85f,
                lastCalibratedEpochMs = System.currentTimeMillis()
            ).sanitizeForSlot(cur.hardwareKey)
            val next = cur.copy(
                activeSlot = AcousticProfileSlot.DEVELOPER,
                autoSwitchingArmed = false,
                developerSlot = clonedDev
            ).sanitize()
            vaultsByHardware[next.hardwareKey] = next
            _activeVault.value = next
            refreshEffectiveTelemetryLocked(next)
            next
        }
        persistAndMirrorVault(context, updated, syncCloud = false)
        return updated
    }

    /**
     * Explicitly promotes tested `DEVELOPER` configuration into `AUTO_QUIET` or `AUTO_NOISY`
     * (never `GENERAL`, which remains strictly immutable).
     */
    fun promoteDeveloperToAutoSlot(
        context: Context?,
        targetAutoSlot: AcousticProfileSlot,
        nowEpochMs: Long = System.currentTimeMillis()
    ): DeviceAcousticVault {
        require(targetAutoSlot == AcousticProfileSlot.AUTO_QUIET || targetAutoSlot == AcousticProfileSlot.AUTO_NOISY) {
            "Can only promote Developer config to AUTO_QUIET or AUTO_NOISY"
        }
        val updated = synchronized(lock) {
            val cur = _activeVault.value
            val promoted = cur.developerSlot.copy(
                slot = targetAutoSlot,
                calibrationConfidence = maxOf(0.88f, cur.configFor(targetAutoSlot).calibrationConfidence),
                sampleDurationMs = maxOf(1500L, cur.developerSlot.sampleDurationMs),
                lastCalibratedEpochMs = nowEpochMs
            ).sanitizeForSlot(cur.hardwareKey)
            val next = when (targetAutoSlot) {
                AcousticProfileSlot.AUTO_QUIET -> cur.copy(
                    activeSlot = AcousticProfileSlot.AUTO_QUIET,
                    autoSwitchingArmed = cur.silentAutoSwapEnabled,
                    autoQuietSlot = promoted
                )
                AcousticProfileSlot.AUTO_NOISY -> cur.copy(
                    activeSlot = AcousticProfileSlot.AUTO_NOISY,
                    autoSwitchingArmed = cur.silentAutoSwapEnabled,
                    autoNoisySlot = promoted
                )
                else -> cur
            }.sanitize()
            vaultsByHardware[next.hardwareKey] = next
            _activeVault.value = next
            refreshEffectiveTelemetryLocked(next)
            next
        }
        persistAndMirrorVault(context, updated, syncCloud = true)
        return updated
    }

    /**
     * Records a verified room calibration pass for `AUTO_QUIET` or `AUTO_NOISY`.
     * Low-confidence / silenced / erratic runs NEVER overwrite saved slot parameters on disk.
     */
    fun recordSlotCalibrationOutcome(
        context: Context?,
        measuredEqDb: Float,
        recommendedGateDbfs: Float,
        silenceThresholdMs: Long,
        sampleDurationMs: Long,
        baselineStdDevDb: Float,
        impulseSpikeRatio: Float,
        nowEpochMs: Long = System.currentTimeMillis()
    ): Pair<DeviceAcousticVault, Float> {
        val targetSlot = if (measuredEqDb >= AcousticVaultDefaults.NOISY_LOWER_BOUND_EQ_DB) {
            AcousticProfileSlot.AUTO_NOISY
        } else {
            AcousticProfileSlot.AUTO_QUIET
        }
        val snrSeparation = if (targetSlot == AcousticProfileSlot.AUTO_NOISY) 13.5f else 9.5f
        val confidence = computeCalibrationConfidence(
            sampleDurationMs = sampleDurationMs,
            baselineStdDevDb = baselineStdDevDb,
            snrSeparationDb = snrSeparation,
            impulseSpikeRatio = impulseSpikeRatio
        )
        if (confidence < AcousticVaultDefaults.CONFIDENCE_GATE_THRESHOLD) {
            // Low-Confidence Safety Guard: refuse to overwrite saved disk slot parameters!
            return _activeVault.value to confidence
        }

        val updated = synchronized(lock) {
            val cur = _activeVault.value
            val baseSlot = cur.configFor(targetSlot)
            val calibratedSlot = baseSlot.copy(
                rmsNoiseGateDb = recommendedGateDbfs,
                silenceThresholdMs = silenceThresholdMs,
                calibrationConfidence = confidence,
                sampleDurationMs = sampleDurationMs,
                baselineVarianceDb = baselineStdDevDb,
                lastCalibratedEpochMs = nowEpochMs
            ).sanitizeForSlot(cur.hardwareKey)

            val next = if (targetSlot == AcousticProfileSlot.AUTO_NOISY) {
                cur.copy(autoNoisySlot = calibratedSlot)
            } else {
                cur.copy(autoQuietSlot = calibratedSlot)
            }.let { v ->
                if (v.silentAutoSwapEnabled && v.isDualAutoConfidenceVerified() &&
                    v.activeSlot != AcousticProfileSlot.DEVELOPER
                ) {
                    v.copy(activeSlot = targetSlot, autoSwitchingArmed = true)
                } else {
                    v
                }
            }.sanitize()

            vaultsByHardware[next.hardwareKey] = next
            _activeVault.value = next
            if (_inChatWarningBanner.value is InChatAcousticWarningBannerState.LowConfidenceWarning) {
                _inChatWarningBanner.value = null
            }
            refreshEffectiveTelemetryLocked(next)
            next
        }
        persistAndMirrorVault(context, updated, syncCloud = true)
        return updated to confidence
    }

    /**
     * Read-only Singleton RMS observer entry point:
     * Updates the rolling 20th-percentile (`P20`) ambient floor using asymmetrical smoothing
     * (`11s` slow attack, `3.5s` fast release) and evaluates Zone A / Zone B / Zone C transitions.
     */
    fun onSingletonRmsSample(
        rawRmsOrDbfs: Float,
        isDbfsInput: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        isTtsOrDictationBusy: Boolean = false,
        context: Context? = null
    ): LiveAcousticTelemetrySnapshot {
        val eqDb = mapToEquivalentRoomDb(rawRmsOrDbfs, isDbfsInput)
        return ingestEquivalentRoomDbSample(
            sampleEqDb = eqDb,
            nowMs = nowMs,
            isTtsOrDictationBusy = isTtsOrDictationBusy,
            context = context
        )
    }

    fun ingestEquivalentRoomDbSample(
        sampleEqDb: Float,
        nowMs: Long = System.currentTimeMillis(),
        isTtsOrDictationBusy: Boolean = false,
        context: Context? = null
    ): LiveAcousticTelemetrySnapshot {
        val clampedSample = if (sampleEqDb.isFinite()) sampleEqDb.coerceIn(20.0f, 84.0f) else 28.0f
        var swappedVaultToPersist: DeviceAcousticVault? = null
        var bannerToEmit: InChatAcousticWarningBannerState? = null
        var triggerSpeechBargeInOnCue = false
        val previousRescueState = _liveTelemetry.value.isSensitivityRescueActive

        val snapshot = synchronized(lock) {
            val dtMs = if (lastRmsSampleTimestampMs > 0L && nowMs >= lastRmsSampleTimestampMs) {
                (nowMs - lastRmsSampleTimestampMs).coerceAtMost(5_000L)
            } else {
                100L
            }
            lastRmsSampleTimestampMs = nowMs

            if (rollingWindowEqDb.size >= ROLLING_WINDOW_MAX_SAMPLES) {
                rollingWindowEqDb.removeFirst()
            }
            rollingWindowEqDb.addLast(clampedSample)

            // Instant speech barge-in check for Timed Wake-Up Cue Card (+8.5 dB above rolling P20 floor)
            if (_timedWakeCueCard.value != null && clampedSample >= (smoothedP20EqDb + 8.5f) && clampedSample >= 42.0f) {
                triggerSpeechBargeInOnCue = true
            }

            val sorted = rollingWindowEqDb.sorted()
            val p20Idx = ((sorted.size - 1) * 0.20f).toInt().coerceIn(0, sorted.lastIndex)
            val windowP20 = sorted[p20Idx]

            val tau = if (windowP20 > smoothedP20EqDb) {
                AcousticVaultDefaults.TAU_ATTACK_MS
            } else {
                AcousticVaultDefaults.TAU_RELEASE_MS
            }
            val alpha = (1.0 - exp(-dtMs.toDouble() / tau)).toFloat().coerceIn(0.001f, 1.0f)
            smoothedP20EqDb = (smoothedP20EqDb + alpha * (windowP20 - smoothedP20EqDb)).coerceIn(20.0f, 82.0f)

            peakDecayEqDb = if (clampedSample >= peakDecayEqDb) {
                clampedSample
            } else {
                maxOf(clampedSample, peakDecayEqDb - (dtMs.toFloat() * 0.012f))
            }

            var vault = _activeVault.value
            val zone = classifyZoneLocked(vault.activeSlot, smoothedP20EqDb)

            // Sensitivity Rescue: AUTO_NOISY held in quiet room (<38 dB eq) for >= 30s
            if (vault.activeSlot == AcousticProfileSlot.AUTO_NOISY &&
                smoothedP20EqDb < AcousticVaultDefaults.QUIET_UPPER_BOUND_EQ_DB
            ) {
                if (quietInNoisyModeStartMs == 0L) {
                    quietInNoisyModeStartMs = nowMs
                }
            } else {
                quietInNoisyModeStartMs = 0L
            }

            // Zone C Cross-Boundary Shift & Confidence Gate
            if (zone == AcousticOperatingZone.ZONE_C_CROSS_BOUNDARY &&
                vault.activeSlot != AcousticProfileSlot.DEVELOPER
            ) {
                val desiredSlot = if (smoothedP20EqDb > AcousticVaultDefaults.NOISY_LOWER_BOUND_EQ_DB) {
                    AcousticProfileSlot.AUTO_NOISY
                } else {
                    AcousticProfileSlot.AUTO_QUIET
                }

                if (vault.silentAutoSwapEnabled &&
                    vault.autoSwitchingArmed &&
                    vault.isDualAutoConfidenceVerified() &&
                    vault.activeSlot != desiredSlot
                ) {
                    val prevSlot = vault.activeSlot
                    vault = vault.copy(activeSlot = desiredSlot).sanitize()
                    vaultsByHardware[vault.hardwareKey] = vault
                    _activeVault.value = vault
                    swappedVaultToPersist = vault
                    crossBoundaryStartMs = 0L
                    quietInNoisyModeStartMs = 0L

                    if (isChatSessionActive) {
                        val msg = if (desiredSlot == AcousticProfileSlot.AUTO_NOISY) {
                            "Fan/noise detected — auto-switched to Auto-Noisy profile"
                        } else {
                            "Room quiet — auto-switched to Auto-Quiet profile"
                        }
                        bannerToEmit = InChatAcousticWarningBannerState.AutoSwapNotice(
                            eventId = bannerEventCounter.getAndIncrement(),
                            fromSlot = prevSlot,
                            toSlot = desiredSlot,
                            message = msg,
                            autoDismissMs = AcousticVaultDefaults.AUTO_SWAP_BANNER_DISMISS_MS,
                            createdAtMs = nowMs
                        )
                    }
                } else if (vault.autoSwitchingArmed && vault.activeSlot != desiredSlot) {
                    if (crossBoundaryStartMs == 0L) {
                        crossBoundaryStartMs = nowMs
                    }
                    val heldMs = (nowMs - crossBoundaryStartMs).coerceAtLeast(0L)
                    val targetConf = vault.configFor(desiredSlot).calibrationConfidence
                    val cooldownMet = (nowMs - lastManualPromptEpochMs) >= AcousticVaultDefaults.MANUAL_PROMPT_COOLDOWN_MS
                    if (heldMs >= AcousticVaultDefaults.MANUAL_PROMPT_HOLD_MS &&
                        !isTtsOrDictationBusy &&
                        cooldownMet &&
                        targetConf < AcousticVaultDefaults.CONFIDENCE_GATE_THRESHOLD
                    ) {
                        lastManualPromptEpochMs = nowMs
                        val warnMsg = if (desiredSlot == AcousticProfileSlot.AUTO_NOISY) {
                            "Noisy environment detected, but Auto-Noisy needs calibration before auto-saving"
                        } else {
                            "Quiet room detected, but Auto-Quiet needs calibration before auto-saving"
                        }
                        bannerToEmit = InChatAcousticWarningBannerState.LowConfidenceWarning(
                            eventId = bannerEventCounter.getAndIncrement(),
                            targetSlot = desiredSlot,
                            currentConfidence = targetConf,
                            message = warnMsg,
                            pinned = true,
                            createdAtMs = nowMs
                        )
                    }
                }
            } else {
                crossBoundaryStartMs = 0L
            }

            refreshEffectiveTelemetryLocked(
                vault = vault,
                instantaneousEqDb = clampedSample,
                nowMs = nowMs
            )
        }

        if (triggerSpeechBargeInOnCue) {
            onImmediateSpeechBargeInDetected("voice_energy_above_floor")
        }
        if (bannerToEmit != null && !isManuallyDismissedBySession) {
            publishInChatBanner(bannerToEmit!!)
        }
        if (swappedVaultToPersist != null) {
            persistAndMirrorVault(context, swappedVaultToPersist!!, syncCloud = true)
        } else if (context != null && snapshot.isSensitivityRescueActive != previousRescueState) {
            applyEffectiveSlotToRuntimeSettings(context.applicationContext ?: context)
        }
        return snapshot
    }

    private fun classifyZoneLocked(activeSlot: AcousticProfileSlot, p20EqDb: Float): AcousticOperatingZone {
        if (p20EqDb in AcousticVaultDefaults.QUIET_UPPER_BOUND_EQ_DB..AcousticVaultDefaults.NOISY_LOWER_BOUND_EQ_DB) {
            return AcousticOperatingZone.ZONE_B_HYSTERESIS_DEADBAND
        }
        return when (activeSlot) {
            AcousticProfileSlot.AUTO_QUIET -> if (p20EqDb > AcousticVaultDefaults.NOISY_LOWER_BOUND_EQ_DB) {
                AcousticOperatingZone.ZONE_C_CROSS_BOUNDARY
            } else {
                AcousticOperatingZone.ZONE_A_IN_BAND
            }
            AcousticProfileSlot.AUTO_NOISY -> if (p20EqDb < AcousticVaultDefaults.QUIET_UPPER_BOUND_EQ_DB) {
                AcousticOperatingZone.ZONE_C_CROSS_BOUNDARY
            } else {
                AcousticOperatingZone.ZONE_A_IN_BAND
            }
            AcousticProfileSlot.GENERAL -> if (p20EqDb > AcousticVaultDefaults.NOISY_LOWER_BOUND_EQ_DB ||
                p20EqDb < AcousticVaultDefaults.QUIET_UPPER_BOUND_EQ_DB
            ) {
                AcousticOperatingZone.ZONE_C_CROSS_BOUNDARY
            } else {
                AcousticOperatingZone.ZONE_A_IN_BAND
            }
            AcousticProfileSlot.DEVELOPER -> AcousticOperatingZone.ZONE_A_IN_BAND
        }
    }

    private fun refreshEffectiveTelemetryLocked(
        vault: DeviceAcousticVault,
        instantaneousEqDb: Float = _liveTelemetry.value.instantaneousVoiceEqDb,
        nowMs: Long = System.currentTimeMillis()
    ): LiveAcousticTelemetrySnapshot {
        val slotCfg = vault.configFor(vault.activeSlot)
        val quietHoldMs = if (quietInNoisyModeStartMs > 0L && nowMs >= quietInNoisyModeStartMs) {
            nowMs - quietInNoisyModeStartMs
        } else {
            0L
        }
        val rescueActive = vault.activeSlot == AcousticProfileSlot.AUTO_NOISY &&
            quietHoldMs >= AcousticVaultDefaults.SENSITIVITY_RESCUE_HOLD_MS
        val quietCfg = vault.configFor(AcousticProfileSlot.AUTO_QUIET)

        val effectiveSens = if (rescueActive) {
            ((slotCfg.wakeSensitivity + quietCfg.wakeSensitivity) * 0.5f).coerceIn(0.48f, 0.92f)
        } else {
            slotCfg.wakeSensitivity
        }
        val effectiveGateDbfs = if (rescueActive) {
            ((slotCfg.rmsNoiseGateDb + quietCfg.rmsNoiseGateDb) * 0.5f).coerceIn(-85f, -12f)
        } else {
            slotCfg.rmsNoiseGateDb
        }

        // Zone A silent micro-recalibration within safety clamps (in-memory only, zero disk churn)
        val driftedFloor = if (vault.activeSlot == AcousticProfileSlot.GENERAL) {
            smoothedP20EqDb.coerceIn(slotCfg.minFloorClampEqDb, slotCfg.maxFloorClampEqDb)
        } else {
            smoothedP20EqDb.coerceIn(slotCfg.minFloorClampEqDb, slotCfg.maxFloorClampEqDb)
        }
        val heldCrossMs = if (crossBoundaryStartMs > 0L && nowMs >= crossBoundaryStartMs) {
            nowMs - crossBoundaryStartMs
        } else {
            0L
        }
        val zone = classifyZoneLocked(vault.activeSlot, smoothedP20EqDb)
        val snap = LiveAcousticTelemetrySnapshot(
            instantaneousVoiceEqDb = instantaneousEqDb,
            peakVoiceEqDb = peakDecayEqDb,
            rollingP20AmbientEqDb = smoothedP20EqDb,
            driftedFloorEqDb = driftedFloor,
            activeZone = zone,
            activeSlot = vault.activeSlot,
            effectiveSensitivity = effectiveSens,
            effectiveNoiseGateDbfs = effectiveGateDbfs,
            isSensitivityRescueActive = rescueActive,
            quietDurationInNoisyModeMs = quietHoldMs,
            sustainedCrossBoundaryMs = heldCrossMs
        )
        _liveTelemetry.value = snap
        return snap
    }

    fun publishInChatBanner(banner: InChatAcousticWarningBannerState) {
        if (isManuallyDismissedBySession) return
        bannerAutoDismissJob?.cancel()
        _inChatWarningBanner.value = banner
        val autoDismissDelayMs = when (banner) {
            is InChatAcousticWarningBannerState.AutoSwapNotice -> banner.autoDismissMs.coerceAtLeast(500L)
            else -> 6_000L
        }
        val expectedId = banner.eventId
        bannerAutoDismissJob = scope.launch {
            delay(autoDismissDelayMs)
            if (_inChatWarningBanner.value?.eventId == expectedId) {
                _inChatWarningBanner.value = null
            }
        }
    }

    fun dismissInChatBanner(permanentForSession: Boolean = true) {
        bannerAutoDismissJob?.cancel()
        bannerAutoDismissJob = null
        if (permanentForSession) {
            isManuallyDismissedBySession = true
        }
        _inChatWarningBanner.value = null
    }

    fun undoLastAutoSwap(context: Context?) {
        val currentBanner = _inChatWarningBanner.value as? InChatAcousticWarningBannerState.AutoSwapNotice
        dismissInChatBanner()
        if (currentBanner != null) {
            selectAcousticSlot(context, currentBanner.fromSlot)
        }
    }

    // =========================================================================
    // Mode-Tagged Usage & Diagnostic Ring Buffer
    // =========================================================================

    fun recordPhraseTriggered(
        phrase: String,
        confidenceScore: Float,
        peakRmsDb: Float,
        nowMs: Long = System.currentTimeMillis(),
        context: Context? = null
    ) {
        val clean = phrase.trim().ifBlank { "gemi" }
        val slot = _activeVault.value.activeSlot
        synchronized(lock) {
            val key = clean.lowercase(Locale.US)
            val prev = _phraseUsageStats.value[key] ?: PhraseModeUsageStat(phrase = clean)
            val nextTotal = prev.totalTriggers + 1
            val nextAvg = if (prev.totalTriggers == 0) {
                confidenceScore.coerceIn(0f, 1f)
            } else {
                ((prev.rollingConfidenceAvg * prev.totalTriggers) + confidenceScore.coerceIn(0f, 1f)) / nextTotal.toFloat()
            }
            val nextBySlot = prev.triggersBySlot.toMutableMap().apply {
                put(slot, (get(slot) ?: 0) + 1)
            }
            val updatedMap = LinkedHashMap(_phraseUsageStats.value).apply {
                put(
                    key,
                    prev.copy(
                        phrase = clean,
                        totalTriggers = nextTotal,
                        lastUsedEpochMs = nowMs,
                        rollingConfidenceAvg = nextAvg,
                        triggersBySlot = nextBySlot
                    )
                )
            }
            _phraseUsageStats.value = updatedMap
        }
        recordDiagnosticInternal(
            slot = slot,
            eventType = ModeDiagnosticEventType.PHRASE_TRIGGERED,
            phrase = clean,
            confidence = confidenceScore,
            threshold = _liveTelemetry.value.effectiveSensitivity,
            detail = "Wake/command matched in ${slot.displayName} (peak ${"%.1f".format(peakRmsDb)} dB)",
            nowMs = nowMs,
            context = context
        )
    }

    fun recordNearMissIf80To95Percent(
        phrase: String,
        confidenceScore: Float,
        threshold: Float,
        peakRmsDb: Float,
        nowMs: Long = System.currentTimeMillis(),
        context: Context? = null
    ): Boolean {
        val safeThr = threshold.coerceIn(0.40f, 0.98f)
        val ratioPct = (confidenceScore / safeThr) * 100.0f
        if (ratioPct < 80.0f || ratioPct > 95.9f || confidenceScore >= safeThr) return false
        val clean = phrase.trim().ifBlank { "gemi" }
        val slot = _activeVault.value.activeSlot
        synchronized(lock) {
            val key = clean.lowercase(Locale.US)
            val prev = _phraseUsageStats.value[key] ?: PhraseModeUsageStat(phrase = clean)
            val nextNmBySlot = prev.nearMissesBySlot.toMutableMap().apply {
                put(slot, (get(slot) ?: 0) + 1)
            }
            val updatedMap = LinkedHashMap(_phraseUsageStats.value).apply {
                put(
                    key,
                    prev.copy(
                        phrase = clean,
                        nearMissCount80To95 = prev.nearMissCount80To95 + 1,
                        nearMissesBySlot = nextNmBySlot
                    )
                )
            }
            _phraseUsageStats.value = updatedMap
        }
        recordDiagnosticInternal(
            slot = slot,
            eventType = ModeDiagnosticEventType.NEAR_MISS_80_95,
            phrase = clean,
            confidence = confidenceScore,
            threshold = safeThr,
            detail = "Near-miss (${"%.0f".format(ratioPct)}% of threshold) in ${slot.displayName}",
            nowMs = nowMs,
            context = context
        )
        return true
    }

    fun recordAudioFocusInterruption(detail: String, nowMs: Long = System.currentTimeMillis(), context: Context? = null) {
        recordDiagnosticInternal(
            slot = _activeVault.value.activeSlot,
            eventType = ModeDiagnosticEventType.AUDIO_FOCUS_INTERRUPTION,
            detail = detail,
            nowMs = nowMs,
            context = context
        )
    }

    fun recordAudioRouteInterruption(detail: String, nowMs: Long = System.currentTimeMillis(), context: Context? = null) {
        recordDiagnosticInternal(
            slot = _activeVault.value.activeSlot,
            eventType = ModeDiagnosticEventType.AUDIO_ROUTE_INTERRUPTION,
            detail = detail,
            nowMs = nowMs,
            context = context
        )
    }

    fun recordZeroAmplitudeStall(
        streakCount: Int,
        audioSource: Int,
        nowMs: Long = System.currentTimeMillis(),
        context: Context? = null
    ) {
        recordDiagnosticInternal(
            slot = _activeVault.value.activeSlot,
            eventType = ModeDiagnosticEventType.ZERO_AMPLITUDE_STALL,
            detail = "Zero-amplitude PCM frame (streak=$streakCount, source=$audioSource)",
            nowMs = nowMs,
            context = context
        )
    }

    fun computeTopAndLeastUsedPhrases(configuredPhrases: Collection<String>): Pair<List<PhraseModeUsageStat>, List<PhraseModeUsageStat>> {
        val map = _phraseUsageStats.value
        val merged = LinkedHashMap<String, PhraseModeUsageStat>()
        map.forEach { (k, v) -> merged[k] = v }
        configuredPhrases.map { it.trim() }.filter { it.isNotBlank() }.forEach { p ->
            val key = p.lowercase(Locale.US)
            if (!merged.containsKey(key)) {
                merged[key] = PhraseModeUsageStat(phrase = p)
            }
        }
        val all = merged.values.toList()
        val topUsed = all.sortedWith(compareByDescending<PhraseModeUsageStat> { it.totalTriggers }.thenByDescending { it.lastUsedEpochMs }).take(4)
        val leastUsed = all.sortedWith(compareBy<PhraseModeUsageStat> { it.totalTriggers }.thenByDescending { it.nearMissCount80To95 }).take(4)
        return topUsed to leastUsed
    }

    // =========================================================================
    // Timed Wake-Up Cue Card (3.5s Countdown + Instant Speech Barge-In)
    // =========================================================================

    fun showTimedWakeCueCard(
        matchedWakePhrase: String,
        targetChatId: Long,
        targetChatTitle: String,
        quickActions: List<TimedWakeCueQuickAction>,
        durationMs: Long = AcousticVaultDefaults.TIMED_WAKE_CUE_DURATION_MS,
        nowMs: Long = System.currentTimeMillis()
    ): TimedWakeCueCardState {
        timedCueCountdownJob?.cancel()
        val snap = _liveTelemetry.value
        val eventId = cueCardEventCounter.getAndIncrement()
        val state = TimedWakeCueCardState(
            eventId = eventId,
            matchedWakePhrase = matchedWakePhrase.trim().ifBlank { "Gemi" },
            targetChatId = targetChatId,
            targetChatTitle = targetChatTitle,
            activeSlot = _activeVault.value.activeSlot,
            isSensitivityRescueActive = snap.isSensitivityRescueActive,
            quickActions = quickActions,
            durationMs = durationMs,
            startedAtEpochMs = nowMs
        )
        _timedWakeCueCard.value = state
        timedCueCountdownJob = scope.launch {
            delay(durationMs.coerceAtLeast(250L))
            if (_timedWakeCueCard.value?.eventId == eventId) {
                _timedWakeCueCard.value = null
            }
        }
        return state
    }

    /**
     * Immediately collapses the Timed Wake-Up Cue Card when live speech onset or partial voice
     * transcript arrives so live capture proceeds with zero clipped syllables.
     */
    fun onImmediateSpeechBargeInDetected(reason: String = "speech_onset") {
        if (_timedWakeCueCard.value != null) {
            timedCueCountdownJob?.cancel()
            timedCueCountdownJob = null
            _timedWakeCueCard.value = null
        }
    }

    fun dismissTimedWakeCueCard() {
        timedCueCountdownJob?.cancel()
        timedCueCountdownJob = null
        _timedWakeCueCard.value = null
    }

    fun resetStateForTest(hardwareKey: HardwareTargetKey = HardwareTargetKey.SAMSUNG_SM_N981U) {
        bannerAutoDismissJob?.cancel()
        timedCueCountdownJob?.cancel()
        synchronized(lock) {
            rollingWindowEqDb.clear()
            lastRmsSampleTimestampMs = 0L
            smoothedP20EqDb = 30.0f
            peakDecayEqDb = 30.0f
            crossBoundaryStartMs = 0L
            quietInNoisyModeStartMs = 0L
            lastManualPromptEpochMs = -AcousticVaultDefaults.MANUAL_PROMPT_COOLDOWN_MS
            HardwareTargetKey.entries.forEach { k ->
                vaultsByHardware[k] = AcousticVaultDefaults.defaultVaultFor(k)
            }
            val v = vaultsByHardware[hardwareKey]!!
            _activeVault.value = v
            _inChatWarningBanner.value = null
            _timedWakeCueCard.value = null
            _diagnosticEntries.value = emptyList()
            _phraseUsageStats.value = emptyMap()
            isChatSessionActive = false
            isManuallyDismissedBySession = false
            initialized = true
            refreshEffectiveTelemetryLocked(v)
        }
    }

    private fun recordDiagnosticInternal(
        slot: AcousticProfileSlot,
        eventType: ModeDiagnosticEventType,
        phrase: String = "",
        confidence: Float = 0f,
        threshold: Float = 0f,
        detail: String = "",
        nowMs: Long = System.currentTimeMillis(),
        context: Context? = null
    ) {
        val snapshotToFlush = synchronized(lock) {
            val created = ModeTaggedDiagnosticEntry(
                id = diagnosticIdCounter.getAndIncrement(),
                timestampMs = nowMs,
                activeSlot = slot,
                eventType = eventType,
                phrase = phrase,
                confidenceScore = confidence.coerceIn(0f, 1f),
                threshold = threshold.coerceIn(0f, 1f),
                rollingRmsEqDb = smoothedP20EqDb,
                detail = detail
            )
            val nextList = (listOf(created) + _diagnosticEntries.value).take(MAX_RING_BUFFER_ENTRIES)
            _diagnosticEntries.value = nextList
            nextList to _phraseUsageStats.value
        }
        val appCtx = context?.applicationContext ?: return
        diagnosticsFlushJob?.cancel()
        diagnosticsFlushJob = scope.launch {
            delay(200L)
            val encoded = AcousticVaultJsonCodec.encodeDiagnostics(snapshotToFlush.first, snapshotToFlush.second)
            runCatching {
                appCtx.deviceProfilesDataStore.edit { prefs ->
                    prefs[KEY_DIAGNOSTICS_RING] = encoded
                }
            }
        }
    }

    private fun persistAndMirrorVault(context: Context?, vault: DeviceAcousticVault, syncCloud: Boolean) {
        val appCtx = context?.applicationContext ?: context ?: return
        applyEffectiveSlotToRuntimeSettings(appCtx)
        val slotCfg = vault.configFor(vault.activeSlot)
        com.example.util.LocalSettingsAndVoiceStore.updateAndPersist(appCtx, mirrorToCloud = false) { current ->
            current.copy(
                autoCalibration = current.autoCalibration.copy(
                    activeAcousticSlot = vault.activeSlot.name,
                    calibrationConfidenceScore = slotCfg.calibrationConfidence,
                    silenceThresholdMs = slotCfg.silenceThresholdMs,
                    wakeSensitivityThreshold = slotCfg.wakeSensitivity
                )
            )
        }
        scope.launch {
            val encoded = AcousticVaultJsonCodec.encodeVault(vault)
            runCatching {
                appCtx.deviceProfilesDataStore.edit { prefs ->
                    prefs[vaultPrefKey(vault.hardwareKey)] = encoded
                }
            }
            if (syncCloud) {
                syncVaultSummaryIntoDeviceEnvelope(appCtx, vault)
            }
        }
    }

    private fun applyEffectiveSlotToRuntimeSettings(context: Context) {
        val snap = _liveTelemetry.value
        val slotCfg = _activeVault.value.configFor(_activeVault.value.activeSlot)
        runCatching {
            AppSettingsManager.setWakeWordSensitivityThreshold(context, snap.effectiveSensitivity)
            val sec = if (slotCfg.silenceThresholdMs <= 0L) {
                0
            } else {
                ((slotCfg.silenceThresholdMs + 500L) / 1000L).toInt().coerceIn(2, 15)
            }
            AppSettingsManager.setDictationSilenceThresholdSec(context, sec)
        }
    }

    private fun syncVaultSummaryIntoDeviceEnvelope(context: Context, vault: DeviceAcousticVault) {
        HardwareProfileOptimizerAndSyncManager.syncAcousticVaultSummaryHealth(
            context = context,
            activeSlotName = vault.activeSlot.name,
            silentAutoSwapEnabled = vault.silentAutoSwapEnabled,
            quietSlotConfidence = vault.autoQuietSlot.calibrationConfidence,
            noisySlotConfidence = vault.autoNoisySlot.calibrationConfidence
        )
    }
}
