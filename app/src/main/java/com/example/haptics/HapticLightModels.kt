package com.example.haptics

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * API-level-safe mapping onto Android [HapticFeedbackConstants] for Galaxy Note 20 5G
 * (LRA actuator, API 33) and Lenovo IdeaTab Gen 2 across minSdk 24..36.
 */
enum class HapticConstantKind(val label: String) {
    CLOCK_TICK("CLOCK_TICK"),
    GESTURE_START("GESTURE_START"),
    CONFIRM("CONFIRM"),
    TOGGLE_ON("TOGGLE_ON"),
    TOGGLE_OFF("TOGGLE_OFF"),
    CONTEXT_CLICK("CONTEXT_CLICK"),
    SEGMENT_TICK("SEGMENT_TICK");

    fun resolvePlatformConstant(): Int = when (this) {
        CLOCK_TICK -> HapticFeedbackConstants.CLOCK_TICK
        GESTURE_START -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.GESTURE_START
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        CONFIRM -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.KEYBOARD_TAP
        }
        TOGGLE_ON -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            HapticFeedbackConstants.TOGGLE_ON
        } else {
            HapticFeedbackConstants.CONTEXT_CLICK
        }
        TOGGLE_OFF -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            HapticFeedbackConstants.TOGGLE_OFF
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
        CONTEXT_CLICK -> HapticFeedbackConstants.CONTEXT_CLICK
        SEGMENT_TICK -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            HapticFeedbackConstants.SEGMENT_TICK
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
    }
}

/**
 * Curated vibration waveform library optimized for both linear actuators and classic ERM motors.
 */
enum class HapticPatternPreset(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val timingsMs: LongArray,
    val baseAmplitudes: IntArray,
    val fallbackDurationMs: Long,
    val hapticConstantKind: HapticConstantKind
) {
    CRISP_TICK(
        id = "crisp_tick",
        displayName = "Crisp Tick",
        subtitle = "Single precision linear tap",
        timingsMs = longArrayOf(0L, 18L),
        baseAmplitudes = intArrayOf(0, 175),
        fallbackDurationMs = 18L,
        hapticConstantKind = HapticConstantKind.CLOCK_TICK
    ),
    DOUBLE_PULSE(
        id = "double_pulse",
        displayName = "Double Pulse",
        subtitle = "Confident dual-beat confirmation",
        timingsMs = longArrayOf(0L, 26L, 46L, 44L),
        baseAmplitudes = intArrayOf(0, 170, 0, 235),
        fallbackDurationMs = 46L,
        hapticConstantKind = HapticConstantKind.CONFIRM
    ),
    RISING_WAVE(
        id = "rising_wave",
        displayName = "Rising Wave",
        subtitle = "Ascending 3-step listening swell",
        timingsMs = longArrayOf(0L, 20L, 36L, 28L, 36L, 42L),
        baseAmplitudes = intArrayOf(0, 125, 0, 180, 0, 240),
        fallbackDurationMs = 54L,
        hapticConstantKind = HapticConstantKind.GESTURE_START
    ),
    SOFT_BREATH(
        id = "soft_breath",
        displayName = "Soft Breath",
        subtitle = "Gentle low-amplitude dictation pulse",
        timingsMs = longArrayOf(0L, 30L, 62L, 24L),
        baseAmplitudes = intArrayOf(0, 130, 0, 165),
        fallbackDurationMs = 32L,
        hapticConstantKind = HapticConstantKind.SEGMENT_TICK
    ),
    CYBER_SURGE(
        id = "cyber_surge",
        displayName = "Cyber Surge",
        subtitle = "Sharp 4-step rhythmic cadence",
        timingsMs = longArrayOf(0L, 18L, 28L, 32L, 30L, 20L, 30L, 46L),
        baseAmplitudes = intArrayOf(0, 180, 0, 220, 0, 160, 0, 250),
        fallbackDurationMs = 60L,
        hapticConstantKind = HapticConstantKind.TOGGLE_ON
    ),
    CALM_SETTLE(
        id = "calm_settle",
        displayName = "Calm Settle",
        subtitle = "Descending completion tap",
        timingsMs = longArrayOf(0L, 32L, 48L, 18L),
        baseAmplitudes = intArrayOf(0, 190, 0, 115),
        fallbackDurationMs = 32L,
        hapticConstantKind = HapticConstantKind.TOGGLE_OFF
    );

    fun scaledAmplitudes(intensity: Float): IntArray {
        val factor = intensity.coerceIn(0.10f, 1.0f)
        return IntArray(baseAmplitudes.size) { idx ->
            val raw = baseAmplitudes[idx]
            if (raw <= 0) 0 else (raw * factor).toInt().coerceIn(20, 255)
        }
    }

    companion object {
        fun fromId(id: String?): HapticPatternPreset =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: DOUBLE_PULSE
    }
}

/**
 * Haptic Profile selector mapping vibration intensities and waveforms to voice activation
 * states and Gemini response types (`Subtle`, `Standard`, `Sharp`, `Extended`).
 */
enum class HapticProfilePreset(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val amplitudeMultiplier: Float,
    val durationMultiplier: Float,
    val listeningPattern: HapticPatternPreset,
    val wakeConfirmedPattern: HapticPatternPreset,
    val dictatingPattern: HapticPatternPreset,
    val geminiResponsePattern: HapticPatternPreset,
    val errorTimingsMs: LongArray,
    val errorAmplitudes: IntArray
) {
    SUBTLE(
        id = "subtle",
        displayName = "Subtle",
        subtitle = "Feather-light micro-ticks for quiet desks & late-night sessions",
        amplitudeMultiplier = 0.62f,
        durationMultiplier = 0.80f,
        listeningPattern = HapticPatternPreset.CRISP_TICK,
        wakeConfirmedPattern = HapticPatternPreset.SOFT_BREATH,
        dictatingPattern = HapticPatternPreset.CRISP_TICK,
        geminiResponsePattern = HapticPatternPreset.CALM_SETTLE,
        errorTimingsMs = longArrayOf(0L, 28L, 48L, 28L),
        errorAmplitudes = intArrayOf(0, 125, 0, 145)
    ),
    STANDARD(
        id = "standard",
        displayName = "Standard",
        subtitle = "Balanced dual-beat confirmation across phone & tablet",
        amplitudeMultiplier = 1.00f,
        durationMultiplier = 1.00f,
        listeningPattern = HapticPatternPreset.RISING_WAVE,
        wakeConfirmedPattern = HapticPatternPreset.DOUBLE_PULSE,
        dictatingPattern = HapticPatternPreset.SOFT_BREATH,
        geminiResponsePattern = HapticPatternPreset.CALM_SETTLE,
        errorTimingsMs = longArrayOf(0L, 42L, 52L, 42L, 52L, 64L),
        errorAmplitudes = intArrayOf(0, 190, 0, 190, 0, 235)
    ),
    SHARP(
        id = "sharp",
        displayName = "Sharp",
        subtitle = "Crisp high-contrast linear snaps for noisy or pocketed carry",
        amplitudeMultiplier = 1.18f,
        durationMultiplier = 0.92f,
        listeningPattern = HapticPatternPreset.CRISP_TICK,
        wakeConfirmedPattern = HapticPatternPreset.CYBER_SURGE,
        dictatingPattern = HapticPatternPreset.DOUBLE_PULSE,
        geminiResponsePattern = HapticPatternPreset.DOUBLE_PULSE,
        errorTimingsMs = longArrayOf(0L, 30L, 34L, 30L, 34L, 76L),
        errorAmplitudes = intArrayOf(0, 235, 0, 235, 0, 255)
    ),
    EXTENDED(
        id = "extended",
        displayName = "Extended",
        subtitle = "Sustained multi-pulse cadences for far-field & accessibility clarity",
        amplitudeMultiplier = 1.12f,
        durationMultiplier = 1.35f,
        listeningPattern = HapticPatternPreset.RISING_WAVE,
        wakeConfirmedPattern = HapticPatternPreset.RISING_WAVE,
        dictatingPattern = HapticPatternPreset.DOUBLE_PULSE,
        geminiResponsePattern = HapticPatternPreset.CYBER_SURGE,
        errorTimingsMs = longArrayOf(0L, 65L, 60L, 65L, 60L, 110L),
        errorAmplitudes = intArrayOf(0, 205, 0, 220, 0, 255)
    );

    companion object {
        fun fromId(id: String?): HapticProfilePreset =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: STANDARD
    }
}

/**
 * Differentiates wake-word confidence levels via distinct tactile signatures.
 */
enum class WakeConfidenceHapticTier(val label: String) {
    PARTIAL_MATCH("Partial Match"),
    CONFIRMED_TRIGGER("Confirmed Trigger")
}

/**
 * Hardware motor capability tier used to normalize haptic intensity consistently
 * across Samsung Galaxy Note 20 5G (`SM-N981U` LRA) and Lenovo IdeaTab Gen 2.
 */
enum class DeviceMotorCapabilityProfile(
    val id: String,
    val displayLabel: String,
    val gainScale: Float,
    val minEffectiveAmplitude: Int
) {
    SAMSUNG_LRA_PRECISION(
        id = "samsung_lra",
        displayLabel = "Samsung LRA Linear Actuator",
        gainScale = 0.94f,
        minEffectiveAmplitude = 28
    ),
    TABLET_OR_ERM_BOOSTED(
        id = "tablet_erm",
        displayLabel = "Tablet / Standard Motor Curve",
        gainScale = 1.16f,
        minEffectiveAmplitude = 58
    ),
    VISUAL_FALLBACK_NO_MOTOR(
        id = "visual_only",
        displayLabel = "Visual Halo Fallback (No Vibrator)",
        gainScale = 0.0f,
        minEffectiveAmplitude = 0
    )
}

/**
 * Curated AMOLED luminous accent color choices for Light Feedback & Light Borders.
 */
enum class LightColorChoice(
    val id: String,
    val displayName: String,
    val colorHex: String,
    val argb: Long
) {
    ELECTRIC_CYAN(
        id = "electric_cyan",
        displayName = "Electric Cyan",
        colorHex = "#38BDF8",
        argb = 0xFF38BDF8L
    ),
    COBALT_PULSE(
        id = "cobalt_pulse",
        displayName = "Cobalt Pulse",
        colorHex = "#3B9EFF",
        argb = 0xFF3B9EFFL
    ),
    EMERALD_GLOW(
        id = "emerald_glow",
        displayName = "Emerald Glow",
        colorHex = "#34D399",
        argb = 0xFF34D399L
    ),
    SOLAR_AMBER(
        id = "solar_amber",
        displayName = "Solar Amber",
        colorHex = "#F59E0B",
        argb = 0xFFF59E0BL
    ),
    NEBULA_VIOLET(
        id = "nebula_violet",
        displayName = "Nebula Violet",
        colorHex = "#A855F7",
        argb = 0xFFA855F7L
    ),
    ROSE_FLARE(
        id = "rose_flare",
        displayName = "Rose Flare",
        colorHex = "#F43F5E",
        argb = 0xFFF43F5EL
    ),
    CRISP_SILVER(
        id = "crisp_silver",
        displayName = "Crisp Silver",
        colorHex = "#E2E8F0",
        argb = 0xFFE2E8F0L
    );

    val color: Color get() = Color(argb)

    companion object {
        fun fromId(id: String?): LightColorChoice =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: ELECTRIC_CYAN
    }
}

/**
 * Predefined Wake-Word Haptic Pattern Sets for real-time auto-sync across known wake words.
 */
enum class WakeWordPatternSet(
    val id: String,
    val displayName: String,
    val description: String,
    val defaultPatternId: String,
    val defaultLightColorId: String,
    val predefinedWordAssignments: Map<String, Pair<String, String>>
) {
    BALANCED_GEMINI(
        id = "balanced_gemini",
        displayName = "Balanced Gemini",
        description = "Precision double-pulse with cyan & cobalt highlights",
        defaultPatternId = HapticPatternPreset.DOUBLE_PULSE.id,
        defaultLightColorId = LightColorChoice.ELECTRIC_CYAN.id,
        predefinedWordAssignments = mapOf(
            "hey gemini" to (HapticPatternPreset.DOUBLE_PULSE.id to LightColorChoice.ELECTRIC_CYAN.id),
            "okay gemini" to (HapticPatternPreset.CRISP_TICK.id to LightColorChoice.COBALT_PULSE.id),
            "gemini assistant" to (HapticPatternPreset.RISING_WAVE.id to LightColorChoice.EMERALD_GLOW.id)
        )
    ),
    CYBER_PULSE(
        id = "cyber_pulse",
        displayName = "Cyber Pulse",
        description = "Energetic surge cadences with violet & electric cyan light",
        defaultPatternId = HapticPatternPreset.CYBER_SURGE.id,
        defaultLightColorId = LightColorChoice.NEBULA_VIOLET.id,
        predefinedWordAssignments = mapOf(
            "hey gemini" to (HapticPatternPreset.CYBER_SURGE.id to LightColorChoice.NEBULA_VIOLET.id),
            "okay gemini" to (HapticPatternPreset.DOUBLE_PULSE.id to LightColorChoice.ELECTRIC_CYAN.id),
            "gemini assistant" to (HapticPatternPreset.RISING_WAVE.id to LightColorChoice.ROSE_FLARE.id)
        )
    ),
    WHISPER_CALM(
        id = "whisper_calm",
        displayName = "Whisper Calm",
        description = "Soft low-amplitude breath taps with emerald & silver light",
        defaultPatternId = HapticPatternPreset.SOFT_BREATH.id,
        defaultLightColorId = LightColorChoice.EMERALD_GLOW.id,
        predefinedWordAssignments = mapOf(
            "hey gemini" to (HapticPatternPreset.SOFT_BREATH.id to LightColorChoice.EMERALD_GLOW.id),
            "okay gemini" to (HapticPatternPreset.CRISP_TICK.id to LightColorChoice.CRISP_SILVER.id),
            "gemini assistant" to (HapticPatternPreset.CALM_SETTLE.id to LightColorChoice.COBALT_PULSE.id)
        )
    ),
    SOLAR_ALERT(
        id = "solar_alert",
        displayName = "Solar Alert",
        description = "High-clarity alerts with warm amber & rose borders",
        defaultPatternId = HapticPatternPreset.RISING_WAVE.id,
        defaultLightColorId = LightColorChoice.SOLAR_AMBER.id,
        predefinedWordAssignments = mapOf(
            "hey gemini" to (HapticPatternPreset.RISING_WAVE.id to LightColorChoice.SOLAR_AMBER.id),
            "okay gemini" to (HapticPatternPreset.CYBER_SURGE.id to LightColorChoice.ROSE_FLARE.id),
            "gemini assistant" to (HapticPatternPreset.DOUBLE_PULSE.id to LightColorChoice.SOLAR_AMBER.id)
        )
    );

    fun resolveForWakeWord(wakeWord: String): Pair<String, String> {
        val normalized = wakeWord.trim().lowercase()
        return predefinedWordAssignments[normalized] ?: (defaultPatternId to defaultLightColorId)
    }

    companion object {
        fun fromId(id: String?): WakeWordPatternSet =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: BALANCED_GEMINI
    }
}

/**
 * General tactile & luminous UI elements managed inside the General Haptic Elements window.
 */
enum class GeneralHapticElement(
    val id: String,
    val displayName: String,
    val description: String,
    val defaultPatternId: String,
    val defaultLightColorId: String,
    val defaultConstantKind: HapticConstantKind
) {
    VOICE_LISTENING(
        id = "voice_listening",
        displayName = "Voice Listening Transition",
        description = "Dual-layer cue when Gemi begins active wake or command listening",
        defaultPatternId = HapticPatternPreset.RISING_WAVE.id,
        defaultLightColorId = LightColorChoice.ELECTRIC_CYAN.id,
        defaultConstantKind = HapticConstantKind.GESTURE_START
    ),
    VOICE_DICTATING(
        id = "voice_dictating",
        displayName = "Voice Dictating Transition",
        description = "Soft precision pulse when live speech dictation starts capturing",
        defaultPatternId = HapticPatternPreset.SOFT_BREATH.id,
        defaultLightColorId = LightColorChoice.EMERALD_GLOW.id,
        defaultConstantKind = HapticConstantKind.TOGGLE_ON
    ),
    VOICE_PROCESSING(
        id = "voice_processing",
        displayName = "Voice Processing Transition",
        description = "Crisp tick + settle cue when handing speech off to Gemini",
        defaultPatternId = HapticPatternPreset.CALM_SETTLE.id,
        defaultLightColorId = LightColorChoice.COBALT_PULSE.id,
        defaultConstantKind = HapticConstantKind.CLOCK_TICK
    ),
    THEME_SWITCH(
        id = "theme_switch",
        displayName = "Theme & Palette Switching",
        description = "Tactile & luminous confirmation when applying themes or wallpapers",
        defaultPatternId = HapticPatternPreset.DOUBLE_PULSE.id,
        defaultLightColorId = LightColorChoice.NEBULA_VIOLET.id,
        defaultConstantKind = HapticConstantKind.CONFIRM
    ),
    WAKE_WORD_MATCH(
        id = "wake_word_match",
        displayName = "Wake Word Detection Match",
        description = "Coordinated vibration & light burst on predefined or custom wake matches",
        defaultPatternId = HapticPatternPreset.DOUBLE_PULSE.id,
        defaultLightColorId = LightColorChoice.ELECTRIC_CYAN.id,
        defaultConstantKind = HapticConstantKind.CONFIRM
    ),
    BUTTONS_AND_PILLS(
        id = "buttons_and_pills",
        displayName = "Buttons & Status Pills",
        description = "Tactile response on key toggles & DraggableSyncStatusBarPill",
        defaultPatternId = HapticPatternPreset.CRISP_TICK.id,
        defaultLightColorId = LightColorChoice.COBALT_PULSE.id,
        defaultConstantKind = HapticConstantKind.CONTEXT_CLICK
    ),
    MENUS_AND_DRAWERS(
        id = "menus_and_drawers",
        displayName = "Menus & Navigation Drawers",
        description = "Subtle tick when opening contextual menus and side drawers",
        defaultPatternId = HapticPatternPreset.CRISP_TICK.id,
        defaultLightColorId = LightColorChoice.CRISP_SILVER.id,
        defaultConstantKind = HapticConstantKind.SEGMENT_TICK
    );

    companion object {
        fun fromId(id: String?): GeneralHapticElement? =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

/**
 * UI surfaces supporting the zero-layout-shift `Modifier.gemiLightBorder` luminous halo.
 */
enum class LightBorderSurfaceTarget(
    val id: String,
    val displayName: String,
    val description: String
) {
    HOME_CARDS(
        id = "home_cards",
        displayName = "Home Session Cards",
        description = "Subtle luminous perimeter around Home chat cards"
    ),
    HOME_MENUS(
        id = "home_menus",
        displayName = "Home Action Menus",
        description = "Overflow and per-card contextual dropdown menus on Home"
    ),
    CHAT_COMPOSER(
        id = "chat_composer",
        displayName = "Chat Input Composers",
        description = "Docked bottom input bar & movable floating composer"
    ),
    CHAT_BUBBLES(
        id = "chat_bubbles",
        displayName = "Chat Message Bubbles",
        description = "Incoming Gemi & outgoing user message cards"
    ),
    STATUS_PILLS(
        id = "status_pills",
        displayName = "Draggable Status Pill",
        description = "Floating sync & voice activity status capsule"
    ),
    DRAWERS_AND_MENUS(
        id = "drawers_and_menus",
        displayName = "Menus & Navigation Drawers",
        description = "Left nav panel, right quick drawer & chat dropdown menus"
    );

    companion object {
        fun fromId(id: String?): LightBorderSurfaceTarget? =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

@Immutable
data class ColorPatternWakeLink(
    val lightColorId: String,
    val patternId: String,
    val linkedWakeWord: String = "Hey Gemini"
)

@Immutable
data class WakeWordHapticOverride(
    val wakeWord: String,
    val patternId: String,
    val lightColorId: String,
    val isCustomOverride: Boolean = true
)

@Immutable
data class GeneralElementLink(
    val elementId: String,
    val patternId: String,
    val lightColorId: String,
    val linkedWakeWord: String = ""
)

@Immutable
data class CustomHapticRhythm(
    val id: String,
    val name: String,
    val tapIntervalsMs: List<Long>,
    val timingsMs: List<Long>,
    val amplitudes: List<Int>,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    val beatCount: Int
        get() = amplitudes.count { it > 0 }.coerceAtLeast(1)

    val totalDurationMs: Long
        get() = timingsMs.sum()

    val isValidWaveform: Boolean
        get() = timingsMs.size >= 2 &&
            timingsMs.size == amplitudes.size &&
            amplitudes.any { it > 0 }
}

@Immutable
data class DeviceHapticOffsetProfile(
    val profileKey: String,
    val deviceDisplayName: String,
    val hardwareTargetName: String,
    val audioRouteTag: String = "BUILTIN_SPEAKER",
    val latencyOffsetMs: Int,
    val calibrationSource: String = "MANUAL_WIZARD",
    val aiSummary: String = "",
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Full persisted Haptic & Light Manager configuration stored asynchronously in
 * Jetpack DataStore (`gemi_studio_settings`), leaving locked Room v29 untouched.
 */
@Immutable
data class HapticLightConfig(
    val vibrationEnabled: Boolean = true,
    val vibrationIntensityEnabled: Boolean = true,
    val vibrationIntensity: Float = DEFAULT_INTENSITY,
    val lightEnabled: Boolean = true,
    val lightBrightnessEnabled: Boolean = true,
    val lightBrightness: Float = DEFAULT_BRIGHTNESS,
    val selectedPatternId: String = HapticPatternPreset.DOUBLE_PULSE.id,
    val selectedLightColorId: String = LightColorChoice.ELECTRIC_CYAN.id,
    val vividModeEnabled: Boolean = false,
    val activeVividPatternId: String = HapticPatternPreset.CYBER_SURGE.id,
    val activeVividColorId: String = LightColorChoice.NEBULA_VIOLET.id,
    val wakeWordPatternSetId: String = WakeWordPatternSet.BALANCED_GEMINI.id,
    val autoSyncWakeWords: Boolean = true,
    val colorLinks: Map<String, ColorPatternWakeLink> = defaultColorLinks(),
    val wakeWordOverrides: Map<String, WakeWordHapticOverride> = emptyMap(),
    val enabledGeneralElements: Set<String> = GeneralHapticElement.entries.map { it.id }.toSet(),
    val generalElementLinks: Map<String, GeneralElementLink> = defaultGeneralElementLinks(),
    val lightBordersMasterEnabled: Boolean = true,
    val enabledLightBorderTargets: Set<String> = LightBorderSurfaceTarget.entries.map { it.id }.toSet(),
    val lightBorderPulseOnVoice: Boolean = true,
    val wakeWordDetectedHapticEnabled: Boolean = true,
    val systemErrorHapticEnabled: Boolean = true,
    val hapticProfileId: String = HapticProfilePreset.STANDARD.id,
    val hapticAudioSyncOffsetMs: Int = DEFAULT_AUDIO_SYNC_OFFSET_MS,
    val useCustomWakeHapticPattern: Boolean = false,
    val customWakeTimingsMs: List<Long> = emptyList(),
    val customWakeAmplitudes: List<Int> = emptyList(),
    val diagnosticHudOverlayEnabled: Boolean = false,
    val hudExpanded: Boolean = true,
    val hudDebugModeEnabled: Boolean = false,
    val hudNormX: Float = DEFAULT_HUD_NORM_X,
    val hudNormY: Float = DEFAULT_HUD_NORM_Y,
    val customRhythmLibrary: List<CustomHapticRhythm> = emptyList(),
    val selectedCustomWakeRhythmId: String = "",
    val deviceHapticOffsetProfiles: Map<String, DeviceHapticOffsetProfile> = emptyMap()
) {
    val activeProfile: HapticProfilePreset
        get() = HapticProfilePreset.fromId(hapticProfileId)

    val activeCustomWakeRhythm: CustomHapticRhythm?
        get() = customRhythmLibrary.firstOrNull {
            it.id == selectedCustomWakeRhythmId && it.isValidWaveform
        } ?: customRhythmLibrary.firstOrNull { it.isValidWaveform }.takeIf { selectedCustomWakeRhythmId.isNotBlank() }

    val effectiveCustomWakeWaveform: Pair<List<Long>, List<Int>>?
        get() {
            val selectedRhythm = customRhythmLibrary.firstOrNull {
                it.id == selectedCustomWakeRhythmId && it.isValidWaveform
            }
            if (selectedRhythm != null) {
                return selectedRhythm.timingsMs to selectedRhythm.amplitudes
            }
            if (customWakeTimingsMs.size >= 2 &&
                customWakeTimingsMs.size == customWakeAmplitudes.size &&
                customWakeAmplitudes.any { it > 0 }
            ) {
                return customWakeTimingsMs to customWakeAmplitudes
            }
            return null
        }

    val hasValidCustomWakePattern: Boolean
        get() = effectiveCustomWakeWaveform != null

    fun resolveDeviceOffsetProfile(hardwareKeyName: String): DeviceHapticOffsetProfile? {
        val clean = hardwareKeyName.trim().uppercase()
        return deviceHapticOffsetProfiles[clean]
            ?: deviceHapticOffsetProfiles.values.firstOrNull {
                it.hardwareTargetName.equals(clean, ignoreCase = true)
            }
    }

    fun resolveEffectiveWakeOffsetMs(hardwareKeyName: String? = null): Int {
        if (!hardwareKeyName.isNullOrBlank()) {
            val matched = resolveDeviceOffsetProfile(hardwareKeyName)
            if (matched != null) {
                return matched.latencyOffsetMs.coerceIn(MIN_AUDIO_SYNC_OFFSET_MS, MAX_AUDIO_SYNC_OFFSET_MS)
            }
        }
        return hapticAudioSyncOffsetMs.coerceIn(MIN_AUDIO_SYNC_OFFSET_MS, MAX_AUDIO_SYNC_OFFSET_MS)
    }

    val activePattern: HapticPatternPreset
        get() = HapticPatternPreset.fromId(if (vividModeEnabled) activeVividPatternId else selectedPatternId)

    val activeLightColor: LightColorChoice
        get() = LightColorChoice.fromId(if (vividModeEnabled) activeVividColorId else selectedLightColorId)

    val effectiveVibrationIntensity: Float
        get() = if (vibrationIntensityEnabled) {
            vibrationIntensity.coerceIn(MIN_SLIDER_VALUE, MAX_SLIDER_VALUE)
        } else {
            BASELINE_INTENSITY
        }

    val effectiveLightBrightness: Float
        get() = if (lightBrightnessEnabled) {
            lightBrightness.coerceIn(MIN_SLIDER_VALUE, MAX_SLIDER_VALUE)
        } else {
            BASELINE_BRIGHTNESS
        }

    fun isLightBorderActiveFor(target: LightBorderSurfaceTarget): Boolean =
        lightEnabled && lightBordersMasterEnabled && target.id in enabledLightBorderTargets

    fun isGeneralElementEnabled(element: GeneralHapticElement): Boolean =
        element.id in enabledGeneralElements

    fun resolveForWakeWord(wakePhrase: String): Pair<HapticPatternPreset, LightColorChoice> {
        val cleanKey = wakePhrase.trim().lowercase()
        val override = wakeWordOverrides.values.firstOrNull {
            it.wakeWord.trim().equals(wakePhrase.trim(), ignoreCase = true)
        }
        if (override != null) {
            return HapticPatternPreset.fromId(override.patternId) to
                LightColorChoice.fromId(override.lightColorId)
        }
        val colorLinkMatch = colorLinks.values.firstOrNull {
            it.linkedWakeWord.isNotBlank() && it.linkedWakeWord.trim().equals(cleanKey, ignoreCase = true)
        }
        if (colorLinkMatch != null) {
            return HapticPatternPreset.fromId(colorLinkMatch.patternId) to
                LightColorChoice.fromId(colorLinkMatch.lightColorId)
        }
        val setPair = WakeWordPatternSet.fromId(wakeWordPatternSetId).resolveForWakeWord(cleanKey)
        return HapticPatternPreset.fromId(setPair.first) to LightColorChoice.fromId(setPair.second)
    }

    companion object {
        const val MIN_SLIDER_VALUE = 0.15f
        const val MAX_SLIDER_VALUE = 1.00f
        const val DEFAULT_INTENSITY = 0.80f
        const val BASELINE_INTENSITY = 0.55f
        const val DEFAULT_BRIGHTNESS = 0.78f
        const val BASELINE_BRIGHTNESS = 0.62f
        const val MIN_AUDIO_SYNC_OFFSET_MS = -100
        const val MAX_AUDIO_SYNC_OFFSET_MS = 250
        const val DEFAULT_AUDIO_SYNC_OFFSET_MS = 18
        const val DEFAULT_HUD_NORM_X = 0.50f
        const val DEFAULT_HUD_NORM_Y = 0.08f
        const val MAX_CUSTOM_RHYTHMS = 16
        const val MAX_VAULT_TAP_INTERVALS = 32
        const val MIN_VAULT_TAP_INTERVAL_MS = 0L
        const val MAX_VAULT_TAP_INTERVAL_MS = 5000L
        const val MIN_VAULT_TOTAL_OFFSET_MS = -100
        const val MAX_VAULT_TOTAL_OFFSET_MS = 300

        fun defaultColorLinks(): Map<String, ColorPatternWakeLink> = mapOf(
            LightColorChoice.ELECTRIC_CYAN.id to ColorPatternWakeLink(
                lightColorId = LightColorChoice.ELECTRIC_CYAN.id,
                patternId = HapticPatternPreset.DOUBLE_PULSE.id,
                linkedWakeWord = "Hey Gemini"
            ),
            LightColorChoice.COBALT_PULSE.id to ColorPatternWakeLink(
                lightColorId = LightColorChoice.COBALT_PULSE.id,
                patternId = HapticPatternPreset.CRISP_TICK.id,
                linkedWakeWord = "Okay Gemini"
            ),
            LightColorChoice.EMERALD_GLOW.id to ColorPatternWakeLink(
                lightColorId = LightColorChoice.EMERALD_GLOW.id,
                patternId = HapticPatternPreset.SOFT_BREATH.id,
                linkedWakeWord = "Gemini Assistant"
            ),
            LightColorChoice.SOLAR_AMBER.id to ColorPatternWakeLink(
                lightColorId = LightColorChoice.SOLAR_AMBER.id,
                patternId = HapticPatternPreset.RISING_WAVE.id,
                linkedWakeWord = ""
            ),
            LightColorChoice.NEBULA_VIOLET.id to ColorPatternWakeLink(
                lightColorId = LightColorChoice.NEBULA_VIOLET.id,
                patternId = HapticPatternPreset.CYBER_SURGE.id,
                linkedWakeWord = ""
            ),
            LightColorChoice.ROSE_FLARE.id to ColorPatternWakeLink(
                lightColorId = LightColorChoice.ROSE_FLARE.id,
                patternId = HapticPatternPreset.CYBER_SURGE.id,
                linkedWakeWord = ""
            ),
            LightColorChoice.CRISP_SILVER.id to ColorPatternWakeLink(
                lightColorId = LightColorChoice.CRISP_SILVER.id,
                patternId = HapticPatternPreset.CALM_SETTLE.id,
                linkedWakeWord = ""
            )
        )

        fun defaultGeneralElementLinks(): Map<String, GeneralElementLink> =
            GeneralHapticElement.entries.associate { element ->
                element.id to GeneralElementLink(
                    elementId = element.id,
                    patternId = element.defaultPatternId,
                    lightColorId = element.defaultLightColorId,
                    linkedWakeWord = ""
                )
            }
    }
}

@Immutable
data class LiveHapticLightPulseState(
    val isPulsing: Boolean = false,
    val colorChoice: LightColorChoice = LightColorChoice.ELECTRIC_CYAN,
    val pattern: HapticPatternPreset = HapticPatternPreset.DOUBLE_PULSE,
    val brightness: Float = HapticLightConfig.DEFAULT_BRIGHTNESS,
    val intensity: Float = HapticLightConfig.DEFAULT_INTENSITY,
    val triggerLabel: String = "Ready",
    val constantUsed: String = HapticConstantKind.CONFIRM.label,
    val sequenceNonce: Long = 0L,
    val triggeredAtMs: Long = 0L
)

@Immutable
data class HapticDispatchRecord(
    val timestampMs: Long,
    val triggerLabel: String,
    val patternId: String,
    val lightColorId: String,
    val hapticConstantLabel: String,
    val effectiveIntensity: Float,
    val effectiveBrightness: Float,
    val hardwareVibrated: Boolean,
    val viewHapticPerformed: Boolean,
    val vividCycled: Boolean
)

/**
 * Portable v74.0 Cloud Backup Vault payload bundling custom tapped waveforms from the
 * Haptic Rhythm Lab and per-device audio-to-haptic latency offset profiles (`SM-N981U`,
 * `LENOVO_TB336FU`, `GENERAL_ANDROID`) without altering Room `v29` or the 26-key `device_profiles` rule.
 */
@Immutable
data class HapticVaultBackupPayload(
    val schemaVersion: Int = 74,
    val exportedAtEpochMs: Long = System.currentTimeMillis(),
    val sourceHardwareKey: String = "GENERAL_ANDROID",
    val selectedCustomRhythmId: String = "",
    val customRhythms: List<CustomHapticRhythm> = emptyList(),
    val deviceOffsetProfiles: Map<String, DeviceHapticOffsetProfile> = emptyMap(),
    val routeLatencyDeltasMs: Map<String, Int> = mapOf(
        "BUILTIN_MIC" to 0,
        "WIRED_HEADSET" to 0,
        "USB_AUDIO" to 25,
        "BLUETOOTH_AUDIO" to 85
    )
)

sealed class HapticVaultRestoreResult {
    data class Success(
        val restoredNewRhythmCount: Int,
        val updatedExistingRhythmCount: Int,
        val totalRhythmCount: Int,
        val restoredOffsetProfileCount: Int,
        val selectedCustomRhythmId: String,
        val payload: HapticVaultBackupPayload
    ) : HapticVaultRestoreResult()

    data class InvalidPayload(
        val errorMessage: String
    ) : HapticVaultRestoreResult()
}

