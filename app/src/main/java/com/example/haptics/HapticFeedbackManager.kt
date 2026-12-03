package com.example.haptics

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import com.example.util.AppSettingsManager
import com.example.util.NotificationDeliveryMode
import com.example.voice.VoiceActivityState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.random.Random

/**
 * Unified Dual-Layer Haptic & Light Feedback Manager for Gemi.
 *
 * Combines:
 * 1. View-level [View.performHapticFeedback] using API-safe [HapticFeedbackConstants]
 *    for ultra-crisp LRA feedback on Samsung Galaxy Note 20 5G (`SM-N981U`).
 * 2. Intensity-scaled [VibrationEffect] waveforms with graceful vibrator-less fallback
 *    on Lenovo IdeaTab Gen 2 variants.
 * 3. Synchronized live light pulse telemetry ([activeLightPulse]) & Vivid auto-cycling.
 */
object HapticFeedbackManager {

    private const val VOICE_TRANSITION_DEBOUNCE_MS = 180L
    private const val MAX_DIAGNOSTIC_EVENTS = 40

    @Volatile
    private var appContextRef: Context? = null

    @Volatile
    private var activeViewRef: WeakReference<View>? = null

    @Volatile
    private var lastVoiceTransitionState: VoiceActivityState = VoiceActivityState.IDLE

    @Volatile
    private var lastVoiceTransitionMs: Long = 0L

    @Volatile
    private var clockMsProvider: () -> Long = { System.currentTimeMillis() }

    @Volatile
    private var testViewHapticHook: ((Int) -> Boolean)? = null

    @Volatile
    private var testHardwareVibrateHook: ((LongArray, IntArray) -> Boolean)? = null

    private var pulseSequenceNonce: Long = 0L

    private val eventBuffer = ConcurrentLinkedDeque<HapticDispatchRecord>()

    private val _activeLightPulse = MutableStateFlow(LiveHapticLightPulseState())
    val activeLightPulse: StateFlow<LiveHapticLightPulseState> = _activeLightPulse.asStateFlow()

    private val _recentDispatchEvents = MutableStateFlow<List<HapticDispatchRecord>>(emptyList())
    val recentDispatchEvents: StateFlow<List<HapticDispatchRecord>> = _recentDispatchEvents.asStateFlow()

    fun hasHardwareVibrator(context: Context?): Boolean {
        val ctx = (context ?: appContextRef) ?: return false
        return runCatching {
            @Suppress("DEPRECATION")
            val legacyVibrator = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (legacyVibrator?.hasVibrator() == true) {
                true
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator?.hasVibrator() == true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun initContext(context: Context) {
        val appCtx = context.applicationContext ?: context
        appContextRef = appCtx
        HapticLightPreferenceRepository.ensureInitialized(appCtx)
    }

    fun attachActiveView(view: View?) {
        activeViewRef = if (view != null) WeakReference(view) else null
    }

    fun configureForTest(
        clockMs: () -> Long = { System.currentTimeMillis() },
        onViewHapticConstant: ((Int) -> Boolean)? = null,
        onHardwareVibrate: ((LongArray, IntArray) -> Boolean)? = null
    ) {
        clockMsProvider = clockMs
        testViewHapticHook = onViewHapticConstant
        testHardwareVibrateHook = onHardwareVibrate
    }

    fun resetForTest() {
        lastVoiceTransitionState = VoiceActivityState.IDLE
        lastVoiceTransitionMs = 0L
        pulseSequenceNonce = 0L
        eventBuffer.clear()
        _recentDispatchEvents.value = emptyList()
        _activeLightPulse.value = LiveHapticLightPulseState()
        testViewHapticHook = null
        testHardwareVibrateHook = null
        clockMsProvider = { System.currentTimeMillis() }
    }

    /**
     * Dispatches dual-layer tactile & light cues when [VoiceActivityState] enters
     * `LISTENING`, `DICTATING`, or `PROCESSING`.
     */
    fun onVoiceActivityTransition(
        context: Context? = appContextRef,
        oldState: VoiceActivityState,
        newState: VoiceActivityState,
        view: View? = activeViewRef?.get()
    ): HapticDispatchRecord? {
        if (oldState == newState) return null
        val targetElement = when (newState) {
            VoiceActivityState.LISTENING -> GeneralHapticElement.VOICE_LISTENING
            VoiceActivityState.DICTATING -> GeneralHapticElement.VOICE_DICTATING
            VoiceActivityState.PROCESSING -> GeneralHapticElement.VOICE_PROCESSING
            else -> {
                lastVoiceTransitionState = newState
                return null
            }
        }
        val now = clockMsProvider()
        if (lastVoiceTransitionState == newState &&
            now - lastVoiceTransitionMs in 0 until VOICE_TRANSITION_DEBOUNCE_MS
        ) {
            return null
        }
        lastVoiceTransitionState = newState
        lastVoiceTransitionMs = now

        val resolvedCtx = context?.applicationContext ?: context ?: appContextRef
        val config = HapticLightPreferenceRepository.configState.value
        if (!config.isGeneralElementEnabled(targetElement)) return null

        val link = config.generalElementLinks[targetElement.id]
        val pattern = HapticPatternPreset.fromId(link?.patternId ?: targetElement.defaultPatternId)
        val color = LightColorChoice.fromId(link?.lightColorId ?: targetElement.defaultLightColorId)

        return dispatchDualLayer(
            context = resolvedCtx,
            view = view,
            pattern = pattern,
            lightColor = color,
            constantKind = targetElement.defaultConstantKind,
            triggerLabel = targetElement.displayName,
            isPreview = false
        )
    }

    fun triggerThemeSwitch(
        context: Context,
        view: View? = activeViewRef?.get(),
        themeLabel: String = "Theme Switched"
    ): HapticDispatchRecord? {
        initContext(context)
        val config = HapticLightPreferenceRepository.configState.value
        if (!config.isGeneralElementEnabled(GeneralHapticElement.THEME_SWITCH)) return null
        val link = config.generalElementLinks[GeneralHapticElement.THEME_SWITCH.id]
        val pattern = HapticPatternPreset.fromId(
            link?.patternId ?: GeneralHapticElement.THEME_SWITCH.defaultPatternId
        )
        val color = LightColorChoice.fromId(
            link?.lightColorId ?: GeneralHapticElement.THEME_SWITCH.defaultLightColorId
        )
        return dispatchDualLayer(
            context = context.applicationContext ?: context,
            view = view,
            pattern = pattern,
            lightColor = color,
            constantKind = GeneralHapticElement.THEME_SWITCH.defaultConstantKind,
            triggerLabel = "Theme Switch: $themeLabel",
            isPreview = false
        )
    }

    fun triggerWakeWordFeedback(
        context: Context,
        wakePhrase: String,
        view: View? = activeViewRef?.get(),
        appliedSyncOffsetMs: Int? = null,
        audioTriggerTimestampMs: Long? = null,
        audioSensorElapsedNanos: Long = 0L
    ): HapticDispatchRecord? {
        initContext(context)
        val config = HapticLightPreferenceRepository.configState.value
        if (!config.wakeWordDetectedHapticEnabled ||
            !AppSettingsManager.isWakeWordDetectedHapticEnabled(context) ||
            !config.isGeneralElementEnabled(GeneralHapticElement.WAKE_WORD_MATCH)
        ) {
            return null
        }
        val (resolvedPattern, resolvedColor) = config.resolveForWakeWord(wakePhrase)
        val activeCustomPair = if (config.useCustomWakeHapticPattern) config.effectiveCustomWakeWaveform else null
        val hwTarget = com.example.profile.HardwareTargetKey.detectFromBuild(
            smallestScreenWidthDp = context.resources?.configuration?.smallestScreenWidthDp ?: 412
        )
        val effectiveOffset = appliedSyncOffsetMs ?: config.resolveEffectiveWakeOffsetMs(hwTarget.name)
        return dispatchDualLayer(
            context = context.applicationContext ?: context,
            view = view,
            pattern = resolvedPattern,
            lightColor = resolvedColor,
            constantKind = HapticConstantKind.CONFIRM,
            triggerLabel = "Wake Word: $wakePhrase",
            isPreview = false,
            customTimingsOverride = activeCustomPair?.first?.toLongArray(),
            customAmplitudesOverride = activeCustomPair?.second?.toIntArray(),
            syncOffsetMsOverride = effectiveOffset,
            audioTriggerTimestampMs = audioTriggerTimestampMs,
            audioSensorElapsedNanos = audioSensorElapsedNanos
        )
    }

    fun emitSynchronizedLightOnly(
        colorChoice: LightColorChoice,
        pattern: HapticPatternPreset,
        triggerLabel: String,
        intensity: Float = HapticLightConfig.DEFAULT_INTENSITY
    ) {
        val config = HapticLightPreferenceRepository.configState.value
        val now = clockMsProvider()
        pulseSequenceNonce += 1L
        _activeLightPulse.value = LiveHapticLightPulseState(
            isPulsing = config.lightEnabled,
            colorChoice = colorChoice,
            pattern = pattern,
            brightness = if (config.lightEnabled) config.effectiveLightBrightness else 0f,
            intensity = intensity.coerceIn(0f, 1f),
            triggerLabel = triggerLabel,
            constantUsed = pattern.hapticConstantKind.label,
            sequenceNonce = pulseSequenceNonce,
            triggeredAtMs = now
        )
    }

    fun triggerGeneralElement(
        context: Context,
        element: GeneralHapticElement,
        labelOverride: String? = null,
        view: View? = activeViewRef?.get()
    ): HapticDispatchRecord? {
        initContext(context)
        val config = HapticLightPreferenceRepository.configState.value
        if (!config.isGeneralElementEnabled(element)) return null
        val link = config.generalElementLinks[element.id]
        val pattern = HapticPatternPreset.fromId(link?.patternId ?: element.defaultPatternId)
        val color = LightColorChoice.fromId(link?.lightColorId ?: element.defaultLightColorId)
        return dispatchDualLayer(
            context = context.applicationContext ?: context,
            view = view,
            pattern = pattern,
            lightColor = color,
            constantKind = element.defaultConstantKind,
            triggerLabel = labelOverride ?: element.displayName,
            isPreview = false
        )
    }

    fun triggerLivePreview(
        context: Context,
        patternId: String? = null,
        lightColorId: String? = null,
        triggerLabel: String = "Live Preview",
        view: View? = activeViewRef?.get()
    ): HapticDispatchRecord? {
        initContext(context)
        val config = HapticLightPreferenceRepository.configState.value
        val pattern = if (patternId != null) HapticPatternPreset.fromId(patternId) else config.activePattern
        val color = if (lightColorId != null) LightColorChoice.fromId(lightColorId) else config.activeLightColor
        return dispatchDualLayer(
            context = context.applicationContext ?: context,
            view = view,
            pattern = pattern,
            lightColor = color,
            constantKind = pattern.hapticConstantKind,
            triggerLabel = triggerLabel,
            isPreview = true
        )
    }

    fun triggerUiGestureTick(
        context: Context,
        constantKind: HapticConstantKind = HapticConstantKind.CLOCK_TICK,
        triggerLabel: String = "UI Gesture Tick",
        view: View? = activeViewRef?.get()
    ): HapticDispatchRecord? {
        initContext(context)
        return dispatchDualLayer(
            context = context.applicationContext ?: context,
            view = view,
            pattern = HapticPatternPreset.CRISP_TICK,
            lightColor = LightColorChoice.ELECTRIC_CYAN,
            constantKind = constantKind,
            triggerLabel = triggerLabel,
            isPreview = false
        )
    }

    fun triggerVoiceGestureFeedback(
        context: Context,
        gestureName: String,
        constantKind: HapticConstantKind = HapticConstantKind.CONFIRM,
        view: View? = activeViewRef?.get()
    ): HapticDispatchRecord? {
        initContext(context)
        val config = HapticLightPreferenceRepository.configState.value
        val link = config.generalElementLinks[GeneralHapticElement.VOICE_LISTENING.id]
        val pattern = HapticPatternPreset.fromId(link?.patternId ?: HapticPatternPreset.CRISP_TICK.id)
        val color = LightColorChoice.fromId(link?.lightColorId ?: LightColorChoice.ELECTRIC_CYAN.id)
        return dispatchDualLayer(
            context = context.applicationContext ?: context,
            view = view,
            pattern = pattern,
            lightColor = color,
            constantKind = constantKind,
            triggerLabel = gestureName,
            isPreview = false
        )
    }

    @Synchronized
    fun dispatchDualLayer(
        context: Context?,
        view: View? = activeViewRef?.get(),
        pattern: HapticPatternPreset,
        lightColor: LightColorChoice,
        constantKind: HapticConstantKind = pattern.hapticConstantKind,
        triggerLabel: String,
        isPreview: Boolean = false,
        customTimingsOverride: LongArray? = null,
        customAmplitudesOverride: IntArray? = null,
        syncOffsetMsOverride: Int? = null,
        audioTriggerTimestampMs: Long? = null,
        audioSensorElapsedNanos: Long = 0L
    ): HapticDispatchRecord? {
        val resolvedContext = context ?: appContextRef
        val config = HapticLightPreferenceRepository.configState.value

        val isMutedByQuietOrSilent = if (!isPreview && resolvedContext != null) {
            val quiet = runCatching { AppSettingsManager.isQuietModeEnabled(resolvedContext) }.getOrDefault(false)
            val silentMode = runCatching {
                AppSettingsManager.getNotificationDeliveryMode(resolvedContext) == NotificationDeliveryMode.SILENT
            }.getOrDefault(false)
            quiet || silentMode
        } else {
            false
        }
        // If Quiet/Silent AND visual light is also disabled, nothing to emit.
        // If visual light is enabled on a tablet or silent profile, keep visual pulses decoupled and active.
        if (isMutedByQuietOrSilent && !config.lightEnabled) {
            return null
        }

        // Vivid mode auto-cycles a randomized pattern + color on every voice & UI trigger
        val (effectiveColor, effectivePattern, vividCycled) = if (config.vividModeEnabled && resolvedContext != null) {
            val (cycledColor, cycledPattern) = HapticLightPreferenceRepository.advanceVividCycle(
                context = resolvedContext,
                random = Random.Default
            )
            Triple(cycledColor, cycledPattern, true)
        } else {
            Triple(lightColor, pattern, false)
        }

        val intensity = config.effectiveVibrationIntensity
        val brightness = config.effectiveLightBrightness
        val platformConstant = constantKind.resolvePlatformConstant()

        val rawTimings = customTimingsOverride ?: effectivePattern.timingsMs
        val rawAmps = customAmplitudesOverride ?: effectivePattern.baseAmplitudes
        val (scaledTimings, scaledAmps) = HapticManager.scaleWaveformForDeviceAndProfile(
            context = resolvedContext,
            baseTimingsMs = rawTimings,
            baseAmplitudes = rawAmps,
            userIntensity = intensity,
            profile = config.activeProfile
        )

        val vibratorPresent = hasHardwareVibrator(resolvedContext)
        val shouldAttemptVibration = config.vibrationEnabled && !isMutedByQuietOrSilent

        // Primary Hardware Layer: Scaled VibrationEffect Waveform (silently skipped when hasVibrator() == false)
        var hardwareVibrated = false
        if (shouldAttemptVibration) {
            val hwHook = testHardwareVibrateHook
            if (hwHook != null) {
                hardwareVibrated = hwHook(scaledTimings, scaledAmps)
            } else if (resolvedContext != null && vibratorPresent) {
                hardwareVibrated = vibrateScaledWaveform(
                    context = resolvedContext,
                    timingsMs = scaledTimings,
                    amplitudes = scaledAmps,
                    fallbackDurationMs = effectivePattern.fallbackDurationMs,
                    isBackgroundVoiceCue = !isPreview
                )
            }
        }

        // Secondary View Layer: runs test hook if registered, or UI-thread fallback only when hardware motor exists
        var viewPerformed = false
        if (shouldAttemptVibration) {
            val hook = testViewHapticHook
            if (hook != null) {
                viewPerformed = hook(platformConstant)
            } else if (!hardwareVibrated && vibratorPresent) {
                val targetView = view ?: activeViewRef?.get()
                if (targetView != null) {
                    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                        viewPerformed = runCatching {
                            @Suppress("DEPRECATION")
                            targetView.performHapticFeedback(
                                platformConstant,
                                HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING
                            )
                        }.getOrDefault(false)
                    } else {
                        targetView.post {
                            runCatching {
                                @Suppress("DEPRECATION")
                                targetView.performHapticFeedback(
                                    platformConstant,
                                    HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING
                                )
                            }
                        }
                    }
                }
            }
        }

        HapticManager.recordExternalDispatchTelemetry(
            triggerLabel = triggerLabel,
            stateMachinePhase = com.example.voice.AudioStateMediator.voiceActivityState.value.name,
            durationMs = scaledTimings.sum(),
            peakAmplitude = scaledAmps.maxOrNull() ?: 0,
            delivered = hardwareVibrated || viewPerformed,
            syncOffsetMs = syncOffsetMsOverride ?: config.hapticAudioSyncOffsetMs,
            audioTriggerTimestampMs = audioTriggerTimestampMs,
            audioSensorElapsedNanos = audioSensorElapsedNanos
        )

        val now = clockMsProvider()
        pulseSequenceNonce += 1L

        // Update live Light Pulse State for UI Visual Preview & active feedback indicators
        if (config.lightEnabled) {
            _activeLightPulse.value = LiveHapticLightPulseState(
                isPulsing = true,
                colorChoice = effectiveColor,
                pattern = effectivePattern,
                brightness = brightness,
                intensity = intensity,
                triggerLabel = triggerLabel,
                constantUsed = constantKind.label,
                sequenceNonce = pulseSequenceNonce,
                triggeredAtMs = now
            )
        } else {
            _activeLightPulse.value = LiveHapticLightPulseState(
                isPulsing = false,
                colorChoice = effectiveColor,
                pattern = effectivePattern,
                brightness = 0f,
                intensity = intensity,
                triggerLabel = triggerLabel,
                constantUsed = constantKind.label,
                sequenceNonce = pulseSequenceNonce,
                triggeredAtMs = now
            )
        }

        val record = HapticDispatchRecord(
            timestampMs = now,
            triggerLabel = triggerLabel,
            patternId = effectivePattern.id,
            lightColorId = effectiveColor.id,
            hapticConstantLabel = constantKind.label,
            effectiveIntensity = if (config.vibrationEnabled) intensity else 0f,
            effectiveBrightness = if (config.lightEnabled) brightness else 0f,
            hardwareVibrated = hardwareVibrated,
            viewHapticPerformed = viewPerformed,
            vividCycled = vividCycled
        )
        eventBuffer.addFirst(record)
        while (eventBuffer.size > MAX_DIAGNOSTIC_EVENTS) {
            eventBuffer.pollLast()
        }
        _recentDispatchEvents.value = eventBuffer.toList()
        return record
    }

    private fun vibrateScaledWaveform(
        context: Context,
        timingsMs: LongArray,
        amplitudes: IntArray,
        fallbackDurationMs: Long,
        isBackgroundVoiceCue: Boolean = true
    ): Boolean {
        return try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator == null || !vibrator.hasVibrator()) {
                return false
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val effect = if (vibrator.hasAmplitudeControl() && timingsMs.size == amplitudes.size && timingsMs.size > 1) {
                    VibrationEffect.createWaveform(timingsMs, amplitudes, -1)
                } else if (timingsMs.size > 2) {
                    VibrationEffect.createWaveform(timingsMs, -1)
                } else {
                    VibrationEffect.createOneShot(fallbackDurationMs, VibrationEffect.DEFAULT_AMPLITUDE)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val usage = if (isBackgroundVoiceCue) {
                        VibrationAttributes.USAGE_COMMUNICATION_REQUEST
                    } else {
                        VibrationAttributes.USAGE_TOUCH
                    }
                    val attrs = VibrationAttributes.Builder()
                        .setUsage(usage)
                        .build()
                    vibrator.vibrate(effect, attrs)
                } else {
                    vibrator.vibrate(effect)
                }
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(fallbackDurationMs)
            }
            true
        } catch (_: Exception) {
            false
        }
    }
}
