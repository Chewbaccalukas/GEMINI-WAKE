package com.example.haptics

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.util.studioSettingsDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.random.Random

/**
 * Asynchronous Jetpack DataStore Preferences repository (`gemi_studio_settings`) for
 * [HapticLightConfig]. Never alters the locked Room `AppDatabase` (`version = 29`).
 */
object HapticLightPreferenceRepository {

    const val KEY_VIBRATION_ENABLED = "haptic_mgr_vibration_enabled_v1"
    const val KEY_VIBRATION_INTENSITY_ENABLED = "haptic_mgr_vibration_intensity_enabled_v1"
    const val KEY_VIBRATION_INTENSITY = "haptic_mgr_vibration_intensity_v1"
    const val KEY_LIGHT_ENABLED = "haptic_mgr_light_enabled_v1"
    const val KEY_LIGHT_BRIGHTNESS_ENABLED = "haptic_mgr_light_brightness_enabled_v1"
    const val KEY_LIGHT_BRIGHTNESS = "haptic_mgr_light_brightness_v1"
    const val KEY_SELECTED_PATTERN_ID = "haptic_mgr_selected_pattern_id_v1"
    const val KEY_SELECTED_LIGHT_COLOR_ID = "haptic_mgr_selected_light_color_id_v1"
    const val KEY_VIVID_MODE_ENABLED = "haptic_mgr_vivid_mode_enabled_v1"
    const val KEY_ACTIVE_VIVID_PATTERN_ID = "haptic_mgr_active_vivid_pattern_id_v1"
    const val KEY_ACTIVE_VIVID_COLOR_ID = "haptic_mgr_active_vivid_color_id_v1"
    const val KEY_WAKE_PATTERN_SET_ID = "haptic_mgr_wake_pattern_set_id_v1"
    const val KEY_AUTO_SYNC_WAKE_WORDS = "haptic_mgr_auto_sync_wake_words_v1"
    const val KEY_COLOR_LINKS_JSON = "haptic_mgr_color_links_json_v1"
    const val KEY_WAKE_OVERRIDES_JSON = "haptic_mgr_wake_overrides_json_v1"
    const val KEY_ENABLED_GENERAL_ELEMENTS = "haptic_mgr_enabled_general_elements_v1"
    const val KEY_GENERAL_ELEMENT_LINKS_JSON = "haptic_mgr_general_element_links_json_v1"
    const val KEY_LIGHT_BORDERS_MASTER_ENABLED = "haptic_mgr_light_borders_master_enabled_v1"
    const val KEY_ENABLED_LIGHT_BORDER_TARGETS = "haptic_mgr_enabled_light_border_targets_v1"
    const val KEY_LIGHT_BORDER_PULSE_ON_VOICE = "haptic_mgr_light_border_pulse_on_voice_v1"
    const val KEY_WAKE_WORD_DETECTED_HAPTIC = "wake_word_detected_haptic_enabled_v53"
    const val KEY_SYSTEM_ERROR_HAPTIC = "haptic_mgr_system_error_enabled_v68"
    const val KEY_HAPTIC_PROFILE_ID = "haptic_mgr_profile_id_v68"
    const val KEY_HAPTIC_AUDIO_SYNC_OFFSET_MS = "haptic_mgr_audio_sync_offset_ms_v68"
    const val KEY_USE_CUSTOM_WAKE_PATTERN = "haptic_mgr_use_custom_wake_pattern_v68"
    const val KEY_CUSTOM_WAKE_WAVEFORM_JSON = "haptic_mgr_custom_wake_waveform_json_v68"
    const val KEY_DIAGNOSTIC_HUD_OVERLAY = "haptic_mgr_diagnostic_hud_overlay_v68"
    const val KEY_HUD_EXPANDED = "haptic_mgr_hud_expanded_v69"
    const val KEY_HUD_DEBUG_MODE = "haptic_mgr_hud_debug_mode_v69"
    const val KEY_HUD_NORM_X = "haptic_mgr_hud_norm_x_v69"
    const val KEY_HUD_NORM_Y = "haptic_mgr_hud_norm_y_v69"
    const val KEY_CUSTOM_RHYTHM_LIBRARY_JSON = "haptic_mgr_custom_rhythm_library_json_v69"
    const val KEY_SELECTED_CUSTOM_RHYTHM_ID = "haptic_mgr_selected_custom_rhythm_id_v69"
    const val KEY_DEVICE_OFFSET_PROFILES_JSON = "haptic_mgr_device_offset_profiles_json_v69"

    private val VIBRATION_ENABLED_PREF = booleanPreferencesKey(KEY_VIBRATION_ENABLED)
    private val VIBRATION_INTENSITY_ENABLED_PREF = booleanPreferencesKey(KEY_VIBRATION_INTENSITY_ENABLED)
    private val VIBRATION_INTENSITY_PREF = floatPreferencesKey(KEY_VIBRATION_INTENSITY)
    private val LIGHT_ENABLED_PREF = booleanPreferencesKey(KEY_LIGHT_ENABLED)
    private val LIGHT_BRIGHTNESS_ENABLED_PREF = booleanPreferencesKey(KEY_LIGHT_BRIGHTNESS_ENABLED)
    private val LIGHT_BRIGHTNESS_PREF = floatPreferencesKey(KEY_LIGHT_BRIGHTNESS)
    private val SELECTED_PATTERN_PREF = stringPreferencesKey(KEY_SELECTED_PATTERN_ID)
    private val SELECTED_LIGHT_COLOR_PREF = stringPreferencesKey(KEY_SELECTED_LIGHT_COLOR_ID)
    private val VIVID_MODE_PREF = booleanPreferencesKey(KEY_VIVID_MODE_ENABLED)
    private val ACTIVE_VIVID_PATTERN_PREF = stringPreferencesKey(KEY_ACTIVE_VIVID_PATTERN_ID)
    private val ACTIVE_VIVID_COLOR_PREF = stringPreferencesKey(KEY_ACTIVE_VIVID_COLOR_ID)
    private val WAKE_PATTERN_SET_PREF = stringPreferencesKey(KEY_WAKE_PATTERN_SET_ID)
    private val AUTO_SYNC_WAKE_PREF = booleanPreferencesKey(KEY_AUTO_SYNC_WAKE_WORDS)
    private val COLOR_LINKS_PREF = stringPreferencesKey(KEY_COLOR_LINKS_JSON)
    private val WAKE_OVERRIDES_PREF = stringPreferencesKey(KEY_WAKE_OVERRIDES_JSON)
    private val ENABLED_GENERAL_ELEMENTS_PREF = stringPreferencesKey(KEY_ENABLED_GENERAL_ELEMENTS)
    private val GENERAL_ELEMENT_LINKS_PREF = stringPreferencesKey(KEY_GENERAL_ELEMENT_LINKS_JSON)
    private val LIGHT_BORDERS_MASTER_PREF = booleanPreferencesKey(KEY_LIGHT_BORDERS_MASTER_ENABLED)
    private val ENABLED_LIGHT_BORDER_TARGETS_PREF = stringPreferencesKey(KEY_ENABLED_LIGHT_BORDER_TARGETS)
    private val LIGHT_BORDER_PULSE_ON_VOICE_PREF = booleanPreferencesKey(KEY_LIGHT_BORDER_PULSE_ON_VOICE)
    private val WAKE_DETECTED_HAPTIC_PREF = booleanPreferencesKey(KEY_WAKE_WORD_DETECTED_HAPTIC)
    private val SYSTEM_ERROR_HAPTIC_PREF = booleanPreferencesKey(KEY_SYSTEM_ERROR_HAPTIC)
    private val HAPTIC_PROFILE_ID_PREF = stringPreferencesKey(KEY_HAPTIC_PROFILE_ID)
    private val HAPTIC_AUDIO_SYNC_OFFSET_PREF = androidx.datastore.preferences.core.intPreferencesKey(KEY_HAPTIC_AUDIO_SYNC_OFFSET_MS)
    private val USE_CUSTOM_WAKE_PATTERN_PREF = booleanPreferencesKey(KEY_USE_CUSTOM_WAKE_PATTERN)
    private val CUSTOM_WAKE_WAVEFORM_JSON_PREF = stringPreferencesKey(KEY_CUSTOM_WAKE_WAVEFORM_JSON)
    private val DIAGNOSTIC_HUD_OVERLAY_PREF = booleanPreferencesKey(KEY_DIAGNOSTIC_HUD_OVERLAY)
    private val HUD_EXPANDED_PREF = booleanPreferencesKey(KEY_HUD_EXPANDED)
    private val HUD_DEBUG_MODE_PREF = booleanPreferencesKey(KEY_HUD_DEBUG_MODE)
    private val HUD_NORM_X_PREF = floatPreferencesKey(KEY_HUD_NORM_X)
    private val HUD_NORM_Y_PREF = floatPreferencesKey(KEY_HUD_NORM_Y)
    private val CUSTOM_RHYTHM_LIBRARY_JSON_PREF = stringPreferencesKey(KEY_CUSTOM_RHYTHM_LIBRARY_JSON)
    private val SELECTED_CUSTOM_RHYTHM_ID_PREF = stringPreferencesKey(KEY_SELECTED_CUSTOM_RHYTHM_ID)
    private val DEVICE_OFFSET_PROFILES_JSON_PREF = stringPreferencesKey(KEY_DEVICE_OFFSET_PROFILES_JSON)

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _configState = MutableStateFlow(HapticLightConfig())
    val configState: StateFlow<HapticLightConfig> = _configState.asStateFlow()

    @Volatile
    private var isInitialized = false

    fun ensureInitialized(context: Context) {
        if (isInitialized) return
        isInitialized = true
        val appContext = context.applicationContext ?: context
        ioScope.launch {
            runCatching { initialize(appContext) }
        }
    }

    suspend fun initialize(context: Context): HapticLightConfig {
        val appContext = context.applicationContext ?: context
        val dsLoaded = observeFromDataStore(appContext).first()
        val localFileExists = com.example.util.LocalSettingsAndVoiceStore.resolveStorageFile(appContext).exists()
        val localState = com.example.util.LocalSettingsAndVoiceStore.ensureLoadedSynchronously(appContext)
        val hasRealVibrator = com.example.haptics.HapticFeedbackManager.hasHardwareVibrator(appContext)
        val merged = if (localFileExists) {
            dsLoaded.copy(
                vibrationEnabled = localState.isHapticEnabled && hasRealVibrator,
                lightEnabled = localState.isVisualPulseEnabled
            )
        } else {
            dsLoaded.copy(vibrationEnabled = dsLoaded.vibrationEnabled && hasRealVibrator)
        }
        _configState.value = merged
        isInitialized = true
        return merged
    }

    fun hydrateHapticAndVisualTogglesFromLocalStore(
        context: Context,
        isHapticEnabled: Boolean,
        isVisualPulseEnabled: Boolean
    ) {
        val hasRealVibrator = com.example.haptics.HapticFeedbackManager.hasHardwareVibrator(context)
        val effectiveVibration = isHapticEnabled && hasRealVibrator
        _configState.value = _configState.value.copy(
            vibrationEnabled = effectiveVibration,
            lightEnabled = isVisualPulseEnabled
        )
    }

    fun observeFromDataStore(context: Context): Flow<HapticLightConfig> {
        val appContext = context.applicationContext ?: context
        return appContext.studioSettingsDataStore.data
            .catch { emit(emptyPreferences()) }
            .map { prefs ->
                val defaultElements = GeneralHapticElement.entries.map { it.id }.toSet()
                val defaultBorders = LightBorderSurfaceTarget.entries.map { it.id }.toSet()

                val colorLinks = prefs[COLOR_LINKS_PREF]?.let { raw ->
                    runCatching { decodeColorLinksJson(raw) }.getOrNull()
                }?.takeIf { it.isNotEmpty() } ?: HapticLightConfig.defaultColorLinks()

                val wakeOverrides = prefs[WAKE_OVERRIDES_PREF]?.let { raw ->
                    runCatching { decodeWakeOverridesJson(raw) }.getOrNull()
                } ?: emptyMap()

                val enabledElements = prefs[ENABLED_GENERAL_ELEMENTS_PREF]?.let { raw ->
                    if (raw == "__NONE__") emptySet()
                    else raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                } ?: defaultElements

                val generalLinks = prefs[GENERAL_ELEMENT_LINKS_PREF]?.let { raw ->
                    runCatching { decodeGeneralLinksJson(raw) }.getOrNull()
                }?.takeIf { it.isNotEmpty() } ?: HapticLightConfig.defaultGeneralElementLinks()

                val enabledBorders = prefs[ENABLED_LIGHT_BORDER_TARGETS_PREF]?.let { raw ->
                    if (raw == "__NONE__") emptySet()
                    else raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                } ?: defaultBorders

                val (customTimings, customAmps) = prefs[CUSTOM_WAKE_WAVEFORM_JSON_PREF]?.let { raw ->
                    runCatching { decodeCustomWaveformJson(raw) }.getOrNull()
                } ?: (emptyList<Long>() to emptyList<Int>())

                val rhythmLibrary = prefs[CUSTOM_RHYTHM_LIBRARY_JSON_PREF]?.let { raw ->
                    runCatching { decodeCustomRhythmLibraryJson(raw) }.getOrNull()
                } ?: emptyList()

                val deviceOffsetProfiles = prefs[DEVICE_OFFSET_PROFILES_JSON_PREF]?.let { raw ->
                    runCatching { decodeDeviceOffsetProfilesJson(raw) }.getOrNull()
                } ?: emptyMap()

                val rawNormX = prefs[HUD_NORM_X_PREF] ?: HapticLightConfig.DEFAULT_HUD_NORM_X
                val rawNormY = prefs[HUD_NORM_Y_PREF] ?: HapticLightConfig.DEFAULT_HUD_NORM_Y

                HapticLightConfig(
                    vibrationEnabled = prefs[VIBRATION_ENABLED_PREF] ?: true,
                    vibrationIntensityEnabled = prefs[VIBRATION_INTENSITY_ENABLED_PREF] ?: true,
                    vibrationIntensity = (prefs[VIBRATION_INTENSITY_PREF] ?: HapticLightConfig.DEFAULT_INTENSITY)
                        .coerceIn(HapticLightConfig.MIN_SLIDER_VALUE, HapticLightConfig.MAX_SLIDER_VALUE),
                    lightEnabled = prefs[LIGHT_ENABLED_PREF] ?: true,
                    lightBrightnessEnabled = prefs[LIGHT_BRIGHTNESS_ENABLED_PREF] ?: true,
                    lightBrightness = (prefs[LIGHT_BRIGHTNESS_PREF] ?: HapticLightConfig.DEFAULT_BRIGHTNESS)
                        .coerceIn(HapticLightConfig.MIN_SLIDER_VALUE, HapticLightConfig.MAX_SLIDER_VALUE),
                    selectedPatternId = HapticPatternPreset.fromId(prefs[SELECTED_PATTERN_PREF]).id,
                    selectedLightColorId = LightColorChoice.fromId(prefs[SELECTED_LIGHT_COLOR_PREF]).id,
                    vividModeEnabled = prefs[VIVID_MODE_PREF] ?: false,
                    activeVividPatternId = HapticPatternPreset.fromId(
                        prefs[ACTIVE_VIVID_PATTERN_PREF] ?: HapticPatternPreset.CYBER_SURGE.id
                    ).id,
                    activeVividColorId = LightColorChoice.fromId(
                        prefs[ACTIVE_VIVID_COLOR_PREF] ?: LightColorChoice.NEBULA_VIOLET.id
                    ).id,
                    wakeWordPatternSetId = WakeWordPatternSet.fromId(prefs[WAKE_PATTERN_SET_PREF]).id,
                    autoSyncWakeWords = prefs[AUTO_SYNC_WAKE_PREF] ?: true,
                    colorLinks = colorLinks,
                    wakeWordOverrides = wakeOverrides,
                    enabledGeneralElements = enabledElements,
                    generalElementLinks = generalLinks,
                    lightBordersMasterEnabled = prefs[LIGHT_BORDERS_MASTER_PREF] ?: true,
                    enabledLightBorderTargets = enabledBorders,
                    lightBorderPulseOnVoice = prefs[LIGHT_BORDER_PULSE_ON_VOICE_PREF] ?: true,
                    wakeWordDetectedHapticEnabled = prefs[WAKE_DETECTED_HAPTIC_PREF] ?: true,
                    systemErrorHapticEnabled = prefs[SYSTEM_ERROR_HAPTIC_PREF] ?: true,
                    hapticProfileId = HapticProfilePreset.fromId(prefs[HAPTIC_PROFILE_ID_PREF]).id,
                    hapticAudioSyncOffsetMs = (prefs[HAPTIC_AUDIO_SYNC_OFFSET_PREF]
                        ?: HapticLightConfig.DEFAULT_AUDIO_SYNC_OFFSET_MS)
                        .coerceIn(HapticLightConfig.MIN_AUDIO_SYNC_OFFSET_MS, HapticLightConfig.MAX_AUDIO_SYNC_OFFSET_MS),
                    useCustomWakeHapticPattern = prefs[USE_CUSTOM_WAKE_PATTERN_PREF] ?: false,
                    customWakeTimingsMs = customTimings,
                    customWakeAmplitudes = customAmps,
                    diagnosticHudOverlayEnabled = prefs[DIAGNOSTIC_HUD_OVERLAY_PREF] ?: false,
                    hudExpanded = prefs[HUD_EXPANDED_PREF] ?: true,
                    hudDebugModeEnabled = prefs[HUD_DEBUG_MODE_PREF] ?: false,
                    hudNormX = if (rawNormX.isFinite()) rawNormX.coerceIn(0f, 1f) else HapticLightConfig.DEFAULT_HUD_NORM_X,
                    hudNormY = if (rawNormY.isFinite()) rawNormY.coerceIn(0f, 1f) else HapticLightConfig.DEFAULT_HUD_NORM_Y,
                    customRhythmLibrary = rhythmLibrary,
                    selectedCustomWakeRhythmId = prefs[SELECTED_CUSTOM_RHYTHM_ID_PREF].orEmpty(),
                    deviceHapticOffsetProfiles = deviceOffsetProfiles
                )
            }
            .distinctUntilChanged()
    }

    suspend fun saveConfig(context: Context, nextConfig: HapticLightConfig): HapticLightConfig {
        val normalized = normalizeConfig(nextConfig)
        _configState.value = normalized
        isInitialized = true
        val appContext = context.applicationContext ?: context
        appContext.studioSettingsDataStore.edit { prefs ->
            prefs[VIBRATION_ENABLED_PREF] = normalized.vibrationEnabled
            prefs[VIBRATION_INTENSITY_ENABLED_PREF] = normalized.vibrationIntensityEnabled
            prefs[VIBRATION_INTENSITY_PREF] = normalized.vibrationIntensity
            prefs[LIGHT_ENABLED_PREF] = normalized.lightEnabled
            prefs[LIGHT_BRIGHTNESS_ENABLED_PREF] = normalized.lightBrightnessEnabled
            prefs[LIGHT_BRIGHTNESS_PREF] = normalized.lightBrightness
            prefs[SELECTED_PATTERN_PREF] = normalized.selectedPatternId
            prefs[SELECTED_LIGHT_COLOR_PREF] = normalized.selectedLightColorId
            prefs[VIVID_MODE_PREF] = normalized.vividModeEnabled
            prefs[ACTIVE_VIVID_PATTERN_PREF] = normalized.activeVividPatternId
            prefs[ACTIVE_VIVID_COLOR_PREF] = normalized.activeVividColorId
            prefs[WAKE_PATTERN_SET_PREF] = normalized.wakeWordPatternSetId
            prefs[AUTO_SYNC_WAKE_PREF] = normalized.autoSyncWakeWords
            prefs[COLOR_LINKS_PREF] = encodeColorLinksJson(normalized.colorLinks)
            prefs[WAKE_OVERRIDES_PREF] = encodeWakeOverridesJson(normalized.wakeWordOverrides)
            prefs[ENABLED_GENERAL_ELEMENTS_PREF] = if (normalized.enabledGeneralElements.isEmpty()) {
                "__NONE__"
            } else {
                normalized.enabledGeneralElements.joinToString(",")
            }
            prefs[GENERAL_ELEMENT_LINKS_PREF] = encodeGeneralLinksJson(normalized.generalElementLinks)
            prefs[LIGHT_BORDERS_MASTER_PREF] = normalized.lightBordersMasterEnabled
            prefs[ENABLED_LIGHT_BORDER_TARGETS_PREF] = if (normalized.enabledLightBorderTargets.isEmpty()) {
                "__NONE__"
            } else {
                normalized.enabledLightBorderTargets.joinToString(",")
            }
            prefs[LIGHT_BORDER_PULSE_ON_VOICE_PREF] = normalized.lightBorderPulseOnVoice
            prefs[WAKE_DETECTED_HAPTIC_PREF] = normalized.wakeWordDetectedHapticEnabled
            prefs[SYSTEM_ERROR_HAPTIC_PREF] = normalized.systemErrorHapticEnabled
            prefs[HAPTIC_PROFILE_ID_PREF] = normalized.hapticProfileId
            prefs[HAPTIC_AUDIO_SYNC_OFFSET_PREF] = normalized.hapticAudioSyncOffsetMs
            prefs[USE_CUSTOM_WAKE_PATTERN_PREF] = normalized.useCustomWakeHapticPattern
            prefs[CUSTOM_WAKE_WAVEFORM_JSON_PREF] = encodeCustomWaveformJson(
                normalized.customWakeTimingsMs,
                normalized.customWakeAmplitudes
            )
            prefs[DIAGNOSTIC_HUD_OVERLAY_PREF] = normalized.diagnosticHudOverlayEnabled
            prefs[HUD_EXPANDED_PREF] = normalized.hudExpanded
            prefs[HUD_DEBUG_MODE_PREF] = normalized.hudDebugModeEnabled
            prefs[HUD_NORM_X_PREF] = normalized.hudNormX
            prefs[HUD_NORM_Y_PREF] = normalized.hudNormY
            prefs[CUSTOM_RHYTHM_LIBRARY_JSON_PREF] = encodeCustomRhythmLibraryJson(normalized.customRhythmLibrary)
            prefs[SELECTED_CUSTOM_RHYTHM_ID_PREF] = normalized.selectedCustomWakeRhythmId
            prefs[DEVICE_OFFSET_PROFILES_JSON_PREF] = encodeDeviceOffsetProfilesJson(normalized.deviceHapticOffsetProfiles)
        }
        com.example.util.LocalSettingsAndVoiceStore.updateAndPersist(appContext) { state ->
            state.copy(
                isHapticEnabled = normalized.vibrationEnabled,
                isVisualPulseEnabled = normalized.lightEnabled
            )
        }
        return normalized
    }

    fun updateConfigAsync(
        context: Context,
        transform: (HapticLightConfig) -> HapticLightConfig
    ): HapticLightConfig {
        val next = normalizeConfig(transform(_configState.value))
        _configState.value = next
        isInitialized = true
        val appContext = context.applicationContext ?: context
        ioScope.launch {
            runCatching { saveConfig(appContext, next) }
        }
        return next
    }

    fun setVibrationEnabled(context: Context, enabled: Boolean) {
        updateConfigAsync(context) { it.copy(vibrationEnabled = enabled) }
        com.example.util.LocalSettingsAndVoiceStore.updateAndPersist(context) { state ->
            state.copy(isHapticEnabled = enabled)
        }
    }

    fun setVibrationIntensityEnabled(context: Context, enabled: Boolean) {
        updateConfigAsync(context) { it.copy(vibrationIntensityEnabled = enabled) }
    }

    fun setVibrationIntensity(context: Context, value: Float) {
        updateConfigAsync(context) {
            it.copy(
                vibrationIntensity = value.coerceIn(
                    HapticLightConfig.MIN_SLIDER_VALUE,
                    HapticLightConfig.MAX_SLIDER_VALUE
                )
            )
        }
    }

    fun setLightEnabled(context: Context, enabled: Boolean) {
        updateConfigAsync(context) { it.copy(lightEnabled = enabled) }
        com.example.util.LocalSettingsAndVoiceStore.updateAndPersist(context) { state ->
            state.copy(isVisualPulseEnabled = enabled)
        }
    }

    fun setLightBrightnessEnabled(context: Context, enabled: Boolean) {
        updateConfigAsync(context) { it.copy(lightBrightnessEnabled = enabled) }
    }

    fun setLightBrightness(context: Context, value: Float) {
        updateConfigAsync(context) {
            it.copy(
                lightBrightness = value.coerceIn(
                    HapticLightConfig.MIN_SLIDER_VALUE,
                    HapticLightConfig.MAX_SLIDER_VALUE
                )
            )
        }
    }

    fun selectPattern(context: Context, patternId: String) {
        val resolved = HapticPatternPreset.fromId(patternId)
        updateConfigAsync(context) { it.copy(selectedPatternId = resolved.id) }
    }

    fun selectLightColor(context: Context, colorId: String) {
        val resolved = LightColorChoice.fromId(colorId)
        updateConfigAsync(context) { it.copy(selectedLightColorId = resolved.id) }
    }

    fun setVividModeEnabled(context: Context, enabled: Boolean, random: Random = Random.Default) {
        updateConfigAsync(context) { current ->
            if (enabled) {
                val (nextColor, nextPattern) = pickNextVividPair(current, random)
                current.copy(
                    vividModeEnabled = true,
                    activeVividColorId = nextColor.id,
                    activeVividPatternId = nextPattern.id
                )
            } else {
                current.copy(vividModeEnabled = false)
            }
        }
    }

    fun advanceVividCycle(context: Context, random: Random = Random.Default): Pair<LightColorChoice, HapticPatternPreset> {
        val current = _configState.value
        val (nextColor, nextPattern) = pickNextVividPair(current, random)
        updateConfigAsync(context) { state ->
            state.copy(
                activeVividColorId = nextColor.id,
                activeVividPatternId = nextPattern.id
            )
        }
        return nextColor to nextPattern
    }

    /**
     * Selects a predefined [WakeWordPatternSet]. When [HapticLightConfig.autoSyncWakeWords] is active,
     * syncs all supplied [knownWakeWords] cleanly in real time while preserving per-word custom overrides.
     */
    fun selectWakeWordPatternSet(
        context: Context,
        setId: String,
        knownWakeWords: List<String> = emptyList()
    ): HapticLightConfig {
        val resolvedSet = WakeWordPatternSet.fromId(setId)
        return updateConfigAsync(context) { current ->
            val updatedOverrides = if (current.autoSyncWakeWords) {
                buildAutoSyncedOverrides(
                    existingOverrides = current.wakeWordOverrides,
                    patternSet = resolvedSet,
                    knownWakeWords = knownWakeWords
                )
            } else {
                current.wakeWordOverrides
            }
            current.copy(
                wakeWordPatternSetId = resolvedSet.id,
                selectedPatternId = if (current.autoSyncWakeWords) resolvedSet.defaultPatternId else current.selectedPatternId,
                selectedLightColorId = if (current.autoSyncWakeWords) resolvedSet.defaultLightColorId else current.selectedLightColorId,
                wakeWordOverrides = updatedOverrides
            )
        }
    }

    fun setAutoSyncWakeWords(
        context: Context,
        enabled: Boolean,
        knownWakeWords: List<String> = emptyList()
    ): HapticLightConfig {
        return updateConfigAsync(context) { current ->
            val set = WakeWordPatternSet.fromId(current.wakeWordPatternSetId)
            val updatedOverrides = if (enabled) {
                buildAutoSyncedOverrides(
                    existingOverrides = current.wakeWordOverrides,
                    patternSet = set,
                    knownWakeWords = knownWakeWords
                )
            } else {
                current.wakeWordOverrides
            }
            current.copy(
                autoSyncWakeWords = enabled,
                wakeWordOverrides = updatedOverrides
            )
        }
    }

    fun syncWakeWordsSnapshot(
        context: Context,
        knownWakeWords: List<String>
    ) {
        val current = _configState.value
        if (!current.autoSyncWakeWords || knownWakeWords.isEmpty()) return
        val set = WakeWordPatternSet.fromId(current.wakeWordPatternSetId)
        val merged = buildAutoSyncedOverrides(
            existingOverrides = current.wakeWordOverrides,
            patternSet = set,
            knownWakeWords = knownWakeWords
        )
        if (merged != current.wakeWordOverrides) {
            updateConfigAsync(context) { it.copy(wakeWordOverrides = merged) }
        }
    }

    fun upsertWakeWordOverride(
        context: Context,
        wakeWord: String,
        patternId: String,
        lightColorId: String,
        isCustomOverride: Boolean = true
    ) {
        val cleanWord = wakeWord.trim()
        if (cleanWord.isEmpty()) return
        val key = cleanWord.lowercase()
        val resolvedPattern = HapticPatternPreset.fromId(patternId).id
        val resolvedColor = LightColorChoice.fromId(lightColorId).id
        updateConfigAsync(context) { current ->
            val updated = current.wakeWordOverrides.toMutableMap()
            updated[key] = WakeWordHapticOverride(
                wakeWord = cleanWord,
                patternId = resolvedPattern,
                lightColorId = resolvedColor,
                isCustomOverride = isCustomOverride
            )
            current.copy(wakeWordOverrides = updated)
        }
    }

    fun clearWakeWordOverride(
        context: Context,
        wakeWord: String
    ) {
        val key = wakeWord.trim().lowercase()
        if (key.isEmpty()) return
        updateConfigAsync(context) { current ->
            val set = WakeWordPatternSet.fromId(current.wakeWordPatternSetId)
            val updated = current.wakeWordOverrides.toMutableMap()
            if (current.autoSyncWakeWords) {
                val (patternId, colorId) = set.resolveForWakeWord(key)
                val preservedName = updated[key]?.wakeWord ?: wakeWord.trim()
                updated[key] = WakeWordHapticOverride(
                    wakeWord = preservedName,
                    patternId = patternId,
                    lightColorId = colorId,
                    isCustomOverride = false
                )
            } else {
                updated.remove(key)
            }
            current.copy(wakeWordOverrides = updated)
        }
    }

    /**
     * Links an individual [LightColorChoice] to a specific [HapticPatternPreset] and wake word,
     * keeping per-word override synced when [linkedWakeWord] is non-blank.
     */
    fun linkColorToPatternAndWakeWord(
        context: Context,
        lightColorId: String,
        patternId: String,
        linkedWakeWord: String
    ) {
        val color = LightColorChoice.fromId(lightColorId)
        val pattern = HapticPatternPreset.fromId(patternId)
        val cleanWake = linkedWakeWord.trim()
        updateConfigAsync(context) { current ->
            val updatedLinks = current.colorLinks.toMutableMap()
            updatedLinks[color.id] = ColorPatternWakeLink(
                lightColorId = color.id,
                patternId = pattern.id,
                linkedWakeWord = cleanWake
            )
            val updatedOverrides = current.wakeWordOverrides.toMutableMap()
            if (cleanWake.isNotEmpty() && current.autoSyncWakeWords) {
                val wakeKey = cleanWake.lowercase()
                updatedOverrides[wakeKey] = WakeWordHapticOverride(
                    wakeWord = cleanWake,
                    patternId = pattern.id,
                    lightColorId = color.id,
                    isCustomOverride = true
                )
            }
            current.copy(
                colorLinks = updatedLinks,
                wakeWordOverrides = updatedOverrides
            )
        }
    }

    fun setGeneralElementEnabled(
        context: Context,
        elementId: String,
        enabled: Boolean
    ) {
        updateConfigAsync(context) { current ->
            val nextSet = current.enabledGeneralElements.toMutableSet()
            if (enabled) nextSet.add(elementId) else nextSet.remove(elementId)
            current.copy(enabledGeneralElements = nextSet)
        }
    }

    fun linkGeneralElement(
        context: Context,
        elementId: String,
        patternId: String,
        lightColorId: String,
        linkedWakeWord: String
    ) {
        val resolvedPattern = HapticPatternPreset.fromId(patternId).id
        val resolvedColor = LightColorChoice.fromId(lightColorId).id
        updateConfigAsync(context) { current ->
            val nextLinks = current.generalElementLinks.toMutableMap()
            nextLinks[elementId] = GeneralElementLink(
                elementId = elementId,
                patternId = resolvedPattern,
                lightColorId = resolvedColor,
                linkedWakeWord = linkedWakeWord.trim()
            )
            current.copy(generalElementLinks = nextLinks)
        }
    }

    fun setLightBordersMasterEnabled(context: Context, enabled: Boolean) {
        updateConfigAsync(context) { it.copy(lightBordersMasterEnabled = enabled) }
    }

    fun setLightBorderTargetEnabled(context: Context, targetId: String, enabled: Boolean) {
        updateConfigAsync(context) { current ->
            val nextTargets = current.enabledLightBorderTargets.toMutableSet()
            if (enabled) nextTargets.add(targetId) else nextTargets.remove(targetId)
            current.copy(enabledLightBorderTargets = nextTargets)
        }
    }

    fun setLightBorderPulseOnVoice(context: Context, enabled: Boolean) {
        updateConfigAsync(context) { it.copy(lightBorderPulseOnVoice = enabled) }
    }

    fun setWakeWordDetectedHapticEnabled(context: Context, enabled: Boolean) {
        com.example.util.AppSettingsManager.setWakeWordDetectedHapticEnabled(context, enabled)
        updateConfigAsync(context) { it.copy(wakeWordDetectedHapticEnabled = enabled) }
    }

    fun setSystemErrorHapticEnabled(context: Context, enabled: Boolean) {
        com.example.util.AppSettingsManager.setSystemErrorHapticEnabled(context, enabled)
        updateConfigAsync(context) { it.copy(systemErrorHapticEnabled = enabled) }
    }

    fun selectHapticProfile(context: Context, profileId: String) {
        val resolved = HapticProfilePreset.fromId(profileId)
        updateConfigAsync(context) {
            it.copy(
                hapticProfileId = resolved.id,
                selectedPatternId = resolved.wakeConfirmedPattern.id
            )
        }
    }

    fun setHapticAudioSyncOffsetMs(context: Context, offsetMs: Int) {
        val clamped = offsetMs.coerceIn(
            HapticLightConfig.MIN_AUDIO_SYNC_OFFSET_MS,
            HapticLightConfig.MAX_AUDIO_SYNC_OFFSET_MS
        )
        updateConfigAsync(context) { it.copy(hapticAudioSyncOffsetMs = clamped) }
    }

    fun saveCustomWakeWaveform(
        context: Context,
        timingsMs: List<Long>,
        amplitudes: List<Int>,
        enableCustomPattern: Boolean = true
    ) {
        val pairCount = minOf(timingsMs.size, amplitudes.size)
        val cleanTimings = timingsMs.take(pairCount).map { it.coerceIn(0L, 1200L) }
        val cleanAmps = amplitudes.take(pairCount).map { it.coerceIn(0, 255) }
        updateConfigAsync(context) {
            it.copy(
                customWakeTimingsMs = cleanTimings,
                customWakeAmplitudes = cleanAmps,
                useCustomWakeHapticPattern = enableCustomPattern && cleanTimings.size >= 2
            )
        }
    }

    fun setUseCustomWakeHapticPattern(context: Context, enabled: Boolean) {
        updateConfigAsync(context) {
            it.copy(useCustomWakeHapticPattern = enabled && it.hasValidCustomWakePattern)
        }
    }

    fun setDiagnosticHudOverlayEnabled(context: Context, enabled: Boolean) {
        updateConfigAsync(context) { it.copy(diagnosticHudOverlayEnabled = enabled) }
    }

    fun setHudExpanded(context: Context, expanded: Boolean) {
        updateConfigAsync(context) { it.copy(hudExpanded = expanded) }
    }

    fun setHudDebugModeEnabled(context: Context, enabled: Boolean) {
        updateConfigAsync(context) { it.copy(hudDebugModeEnabled = enabled) }
    }

    fun setHudNormalizedPosition(context: Context, normX: Float, normY: Float) {
        val safeX = if (normX.isFinite()) normX.coerceIn(0f, 1f) else HapticLightConfig.DEFAULT_HUD_NORM_X
        val safeY = if (normY.isFinite()) normY.coerceIn(0f, 1f) else HapticLightConfig.DEFAULT_HUD_NORM_Y
        updateConfigAsync(context) { it.copy(hudNormX = safeX, hudNormY = safeY) }
    }

    fun resetHudNormalizedPosition(context: Context) {
        updateConfigAsync(context) {
            it.copy(
                hudNormX = HapticLightConfig.DEFAULT_HUD_NORM_X,
                hudNormY = HapticLightConfig.DEFAULT_HUD_NORM_Y
            )
        }
    }

    fun saveCustomRhythmToLab(
        context: Context,
        rhythm: CustomHapticRhythm,
        selectAsPrimaryWake: Boolean = true
    ): CustomHapticRhythm {
        val pairCount = minOf(rhythm.timingsMs.size, rhythm.amplitudes.size)
        val cleanTimings = rhythm.timingsMs.take(pairCount).map { it.coerceIn(0L, 2500L) }
        val cleanAmps = rhythm.amplitudes.take(pairCount).map { it.coerceIn(0, 255) }
        val cleanIntervals = rhythm.tapIntervalsMs.map { it.coerceIn(18L, 2500L) }
        val cleanId = rhythm.id.trim().ifBlank { "rhythm_${System.currentTimeMillis()}" }
        val cleanName = rhythm.name.trim().ifBlank { "Custom Rhythm" }.take(40)
        val sanitized = CustomHapticRhythm(
            id = cleanId,
            name = cleanName,
            tapIntervalsMs = cleanIntervals,
            timingsMs = cleanTimings,
            amplitudes = cleanAmps,
            createdAtMs = rhythm.createdAtMs
        )
        updateConfigAsync(context) { current ->
            val updatedList = (listOf(sanitized) + current.customRhythmLibrary.filterNot { it.id == cleanId })
                .take(HapticLightConfig.MAX_CUSTOM_RHYTHMS)
            if (selectAsPrimaryWake && sanitized.isValidWaveform) {
                current.copy(
                    customRhythmLibrary = updatedList,
                    selectedCustomWakeRhythmId = cleanId,
                    customWakeTimingsMs = cleanTimings,
                    customWakeAmplitudes = cleanAmps,
                    useCustomWakeHapticPattern = true
                )
            } else {
                current.copy(customRhythmLibrary = updatedList)
            }
        }
        return sanitized
    }

    fun selectPrimaryWakeCustomRhythm(context: Context, rhythmId: String) {
        val cleanId = rhythmId.trim()
        updateConfigAsync(context) { current ->
            val chosen = current.customRhythmLibrary.firstOrNull { it.id == cleanId && it.isValidWaveform }
            if (chosen != null) {
                current.copy(
                    selectedCustomWakeRhythmId = chosen.id,
                    customWakeTimingsMs = chosen.timingsMs,
                    customWakeAmplitudes = chosen.amplitudes,
                    useCustomWakeHapticPattern = true
                )
            } else {
                current
            }
        }
    }

    fun deleteCustomRhythmFromLab(context: Context, rhythmId: String) {
        val cleanId = rhythmId.trim()
        if (cleanId.isEmpty()) return
        updateConfigAsync(context) { current ->
            val remaining = current.customRhythmLibrary.filterNot { it.id == cleanId }
            val wasSelected = current.selectedCustomWakeRhythmId == cleanId
            val nextFallback = if (wasSelected) remaining.firstOrNull { it.isValidWaveform } else null
            current.copy(
                customRhythmLibrary = remaining,
                selectedCustomWakeRhythmId = when {
                    !wasSelected -> current.selectedCustomWakeRhythmId
                    nextFallback != null -> nextFallback.id
                    else -> ""
                },
                customWakeTimingsMs = when {
                    !wasSelected -> current.customWakeTimingsMs
                    nextFallback != null -> nextFallback.timingsMs
                    else -> emptyList()
                },
                customWakeAmplitudes = when {
                    !wasSelected -> current.customWakeAmplitudes
                    nextFallback != null -> nextFallback.amplitudes
                    else -> emptyList()
                },
                useCustomWakeHapticPattern = if (wasSelected && nextFallback == null) {
                    false
                } else {
                    current.useCustomWakeHapticPattern
                }
            )
        }
    }

    fun saveDeviceHapticOffsetProfile(
        context: Context,
        profile: DeviceHapticOffsetProfile,
        applyAsActiveOffset: Boolean = true
    ): DeviceHapticOffsetProfile {
        val cleanKey = profile.profileKey.trim().uppercase().ifBlank { "GENERAL_ANDROID" }
        val clampedOffset = profile.latencyOffsetMs.coerceIn(
            HapticLightConfig.MIN_AUDIO_SYNC_OFFSET_MS,
            HapticLightConfig.MAX_AUDIO_SYNC_OFFSET_MS
        )
        val sanitized = profile.copy(
            profileKey = cleanKey,
            hardwareTargetName = profile.hardwareTargetName.trim().uppercase().ifBlank { cleanKey },
            deviceDisplayName = profile.deviceDisplayName.trim().ifBlank { cleanKey },
            latencyOffsetMs = clampedOffset
        )
        updateConfigAsync(context) { current ->
            val nextMap = current.deviceHapticOffsetProfiles.toMutableMap()
            nextMap[cleanKey] = sanitized
            current.copy(
                deviceHapticOffsetProfiles = nextMap,
                hapticAudioSyncOffsetMs = if (applyAsActiveOffset) clampedOffset else current.hapticAudioSyncOffsetMs
            )
        }
        return sanitized
    }

    fun deleteDeviceHapticOffsetProfile(context: Context, profileKey: String) {
        val cleanKey = profileKey.trim().uppercase()
        if (cleanKey.isEmpty()) return
        updateConfigAsync(context) { current ->
            val nextMap = current.deviceHapticOffsetProfiles.toMutableMap()
            nextMap.remove(cleanKey)
            current.copy(deviceHapticOffsetProfiles = nextMap)
        }
    }

    private const val HAPTIC_VAULT_CACHE_FILE_NAME = "haptic_cloud_vault_v74.json"

    fun resolveHapticVaultCacheFile(context: Context): java.io.File {
        val appContext = context.applicationContext ?: context
        return java.io.File(appContext.filesDir, HAPTIC_VAULT_CACHE_FILE_NAME)
    }

    /**
     * Builds a sanitized [HapticVaultBackupPayload] snapshot from the active [HapticLightConfig].
     */
    fun buildHapticVaultBackupPayload(
        context: Context,
        sourceHardwareKeyOverride: String? = null
    ): HapticVaultBackupPayload {
        val current = _configState.value
        val detectedHw = sourceHardwareKeyOverride?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
            ?: com.example.profile.HardwareTargetKey.detectFromBuild(
                smallestScreenWidthDp = context.resources?.configuration?.smallestScreenWidthDp ?: 412
            ).name
        val sanitizedRhythms = current.customRhythmLibrary.mapNotNull { sanitizeCustomRhythmForVault(it) }
        val sanitizedOffsets = current.deviceHapticOffsetProfiles.entries.associate { (k, profile) ->
            val cleanKey = k.trim().uppercase().ifBlank { profile.profileKey.trim().uppercase() }
            cleanKey to profile.copy(
                profileKey = cleanKey,
                latencyOffsetMs = profile.latencyOffsetMs.coerceIn(
                    HapticLightConfig.MIN_VAULT_TOTAL_OFFSET_MS,
                    HapticLightConfig.MAX_VAULT_TOTAL_OFFSET_MS
                )
            )
        }
        return HapticVaultBackupPayload(
            schemaVersion = 74,
            exportedAtEpochMs = System.currentTimeMillis(),
            sourceHardwareKey = detectedHw,
            selectedCustomRhythmId = current.selectedCustomWakeRhythmId,
            customRhythms = sanitizedRhythms,
            deviceOffsetProfiles = sanitizedOffsets,
            routeLatencyDeltasMs = mapOf(
                "BUILTIN_MIC" to com.example.voice.AudioStateMediator.ROUTE_DELTA_BUILTIN_OR_WIRED_MS,
                "WIRED_HEADSET" to com.example.voice.AudioStateMediator.ROUTE_DELTA_BUILTIN_OR_WIRED_MS,
                "USB_AUDIO" to com.example.voice.AudioStateMediator.ROUTE_DELTA_USB_AUDIO_MS,
                "BLUETOOTH_AUDIO" to com.example.voice.AudioStateMediator.ROUTE_DELTA_BLUETOOTH_AUDIO_MS
            )
        )
    }

    /**
     * Serializes the active Haptic Rhythm Library and Device Offset Profiles to JSON and writes
     * a local Cloud Vault snapshot file (`filesDir/haptic_cloud_vault_v74.json`).
     */
    fun exportHapticVaultBackupJson(
        context: Context,
        sourceHardwareKeyOverride: String? = null
    ): String {
        val payload = buildHapticVaultBackupPayload(context, sourceHardwareKeyOverride)
        val root = JSONObject()
            .put("schemaVersion", payload.schemaVersion)
            .put("exportedAtEpochMs", payload.exportedAtEpochMs)
            .put("sourceHardwareKey", payload.sourceHardwareKey)
            .put("selectedCustomRhythmId", payload.selectedCustomRhythmId)
            .put("customRhythms", org.json.JSONArray(encodeCustomRhythmLibraryJson(payload.customRhythms)))
            .put("deviceOffsetProfiles", JSONObject(encodeDeviceOffsetProfilesJson(payload.deviceOffsetProfiles)))
        val routesObj = JSONObject()
        payload.routeLatencyDeltasMs.forEach { (k, v) -> routesObj.put(k, v) }
        root.put("routeLatencyDeltasMs", routesObj)
        val jsonString = root.toString()
        runCatching {
            resolveHapticVaultCacheFile(context).writeText(jsonString)
        }
        return jsonString
    }

    fun getCachedHapticVaultBackupJson(context: Context): String? {
        return runCatching {
            val file = resolveHapticVaultCacheFile(context)
            if (file.exists()) file.readText().takeIf { it.isNotBlank() } else null
        }.getOrNull()
    }

    private fun sanitizeCustomRhythmForVault(rhythm: CustomHapticRhythm): CustomHapticRhythm? {
        val cleanId = rhythm.id.trim()
        if (cleanId.isEmpty()) return null
        val cleanName = rhythm.name.trim().take(64).ifBlank { "Custom Rhythm" }
        val clampedIntervals = rhythm.tapIntervalsMs
            .take(HapticLightConfig.MAX_VAULT_TAP_INTERVALS)
            .map { it.coerceIn(HapticLightConfig.MIN_VAULT_TAP_INTERVAL_MS, HapticLightConfig.MAX_VAULT_TAP_INTERVAL_MS) }
        val pairCount = minOf(rhythm.timingsMs.size, rhythm.amplitudes.size)
        val (finalTimings, finalAmps) = if (pairCount >= 2) {
            val maxTimings = HapticLightConfig.MAX_VAULT_TAP_INTERVALS * 2 + 2
            val tList = rhythm.timingsMs.take(maxTimings).map {
                it.coerceIn(HapticLightConfig.MIN_VAULT_TAP_INTERVAL_MS, HapticLightConfig.MAX_VAULT_TAP_INTERVAL_MS)
            }
            val aList = rhythm.amplitudes.take(maxTimings).map { it.coerceIn(0, 255) }
            if (aList.any { it > 0 }) {
                tList to aList
            } else {
                val seq = HapticManager.buildWaveformFromTapIntervals(clampedIntervals.ifEmpty { listOf(120L) })
                seq.timingsMs to seq.amplitudes
            }
        } else {
            val seq = HapticManager.buildWaveformFromTapIntervals(clampedIntervals.ifEmpty { listOf(120L) })
            seq.timingsMs to seq.amplitudes
        }
        return CustomHapticRhythm(
            id = cleanId,
            name = cleanName,
            tapIntervalsMs = clampedIntervals,
            timingsMs = finalTimings,
            amplitudes = finalAmps,
            createdAtMs = rhythm.createdAtMs.coerceAtLeast(0L)
        )
    }

    /**
     * Parses and validates a Haptic Cloud Vault JSON bundle with `runCatching` crash-protection:
     * - Deduplicates `customRhythms` by `id` (last wins within payload)
     * - Clamps `tapIntervalsMs` (`<= 32` taps, `0..5000ms` per interval)
     * - Clamps `deviceOffsetProfiles` `latencyOffsetMs` (`-100..300ms`)
     */
    fun parseAndSanitizeHapticVaultBackupJson(rawJson: String): Result<HapticVaultBackupPayload> {
        return runCatching {
            val trimmed = rawJson.trim()
            require(trimmed.startsWith("{") && trimmed.endsWith("}")) {
                "Malformed Haptic Vault JSON payload"
            }
            val root = JSONObject(trimmed)
            val schemaVersion = root.optInt("schemaVersion", 74).coerceIn(1, 999)
            val exportedAt = root.optLong("exportedAtEpochMs", 0L).coerceAtLeast(0L)
            val sourceHw = root.optString("sourceHardwareKey", "GENERAL_ANDROID")
                .trim()
                .uppercase()
                .ifBlank { "GENERAL_ANDROID" }
            val selectedRhythmId = root.optString("selectedCustomRhythmId", "").trim()

            // Parse and clamp custom rhythms (<= 32 tap intervals, 0..5000ms) with id deduplication
            val rhythmsArr = root.optJSONArray("customRhythms")
            val dedupedRhythms = LinkedHashMap<String, CustomHapticRhythm>()
            if (rhythmsArr != null) {
                for (idx in 0 until rhythmsArr.length()) {
                    val obj = rhythmsArr.optJSONObject(idx) ?: continue
                    val id = obj.optString("id", "").trim()
                    if (id.isEmpty()) continue
                    val name = obj.optString("name", "Custom Rhythm").trim().take(64).ifBlank { "Custom Rhythm" }
                    val intervalsArr = obj.optJSONArray("tapIntervalsMs")
                    val rawIntervals = ArrayList<Long>()
                    if (intervalsArr != null) {
                        val cap = minOf(intervalsArr.length(), HapticLightConfig.MAX_VAULT_TAP_INTERVALS)
                        for (i in 0 until cap) {
                            rawIntervals.add(
                                intervalsArr.optLong(i, 120L).coerceIn(
                                    HapticLightConfig.MIN_VAULT_TAP_INTERVAL_MS,
                                    HapticLightConfig.MAX_VAULT_TAP_INTERVAL_MS
                                )
                            )
                        }
                    }
                    val tArr = obj.optJSONArray("timingsMs")
                    val aArr = obj.optJSONArray("amplitudes")
                    val rawTimings = ArrayList<Long>()
                    val rawAmps = ArrayList<Int>()
                    if (tArr != null && aArr != null) {
                        val count = minOf(tArr.length(), aArr.length(), HapticLightConfig.MAX_VAULT_TAP_INTERVALS * 2 + 2)
                        for (i in 0 until count) {
                            rawTimings.add(
                                tArr.optLong(i, 0L).coerceIn(
                                    HapticLightConfig.MIN_VAULT_TAP_INTERVAL_MS,
                                    HapticLightConfig.MAX_VAULT_TAP_INTERVAL_MS
                                )
                            )
                            rawAmps.add(aArr.optInt(i, 0).coerceIn(0, 255))
                        }
                    }
                    val candidate = CustomHapticRhythm(
                        id = id,
                        name = name,
                        tapIntervalsMs = rawIntervals,
                        timingsMs = rawTimings,
                        amplitudes = rawAmps,
                        createdAtMs = obj.optLong("createdAtMs", 0L).coerceAtLeast(0L)
                    )
                    val sanitized = sanitizeCustomRhythmForVault(candidate) ?: continue
                    dedupedRhythms[sanitized.id] = sanitized
                }
            }

            // Parse and clamp device offset profiles (-100..300ms)
            val profilesObj = root.optJSONObject("deviceOffsetProfiles")
            val sanitizedProfiles = LinkedHashMap<String, DeviceHapticOffsetProfile>()
            if (profilesObj != null) {
                val keys = profilesObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val obj = profilesObj.optJSONObject(key) ?: continue
                    val cleanKey = obj.optString("profileKey", key).trim().uppercase()
                    if (cleanKey.isEmpty()) continue
                    val clampedOffset = obj.optInt("latencyOffsetMs", HapticLightConfig.DEFAULT_AUDIO_SYNC_OFFSET_MS)
                        .coerceIn(
                            HapticLightConfig.MIN_VAULT_TOTAL_OFFSET_MS,
                            HapticLightConfig.MAX_VAULT_TOTAL_OFFSET_MS
                        )
                    sanitizedProfiles[cleanKey] = DeviceHapticOffsetProfile(
                        profileKey = cleanKey,
                        deviceDisplayName = obj.optString("deviceDisplayName", cleanKey).trim().ifBlank { cleanKey },
                        hardwareTargetName = obj.optString("hardwareTargetName", cleanKey).trim().uppercase().ifBlank { cleanKey },
                        audioRouteTag = obj.optString("audioRouteTag", "BUILTIN_SPEAKER").trim().ifBlank { "BUILTIN_SPEAKER" },
                        latencyOffsetMs = clampedOffset,
                        calibrationSource = obj.optString("calibrationSource", "CLOUD_VAULT_RESTORE").trim().ifBlank { "CLOUD_VAULT_RESTORE" },
                        aiSummary = obj.optString("aiSummary", ""),
                        updatedAtMs = obj.optLong("updatedAtMs", 0L).coerceAtLeast(0L)
                    )
                }
            }

            HapticVaultBackupPayload(
                schemaVersion = schemaVersion,
                exportedAtEpochMs = exportedAt,
                sourceHardwareKey = sourceHw,
                selectedCustomRhythmId = selectedRhythmId,
                customRhythms = dedupedRhythms.values.toList().take(HapticLightConfig.MAX_CUSTOM_RHYTHMS),
                deviceOffsetProfiles = sanitizedProfiles
            )
        }
    }

    /**
     * Idempotently restores a Haptic Cloud Vault JSON bundle into [HapticLightPreferenceRepository]:
     * - Upserts [CustomHapticRhythm] entries by `id` (never creates duplicate rhythm IDs on repeated restore)
     * - Clamps `tapIntervalsMs` (`<= 32` taps, `0..5000ms`) and device offsets (`-100..300ms`)
     * - Wrapped in `runCatching` so malformed or older vault snapshots return [HapticVaultRestoreResult.InvalidPayload] safely.
     */
    fun restoreHapticVaultBackupJson(
        context: Context,
        rawJson: String,
        persistToDataStore: Boolean = true
    ): HapticVaultRestoreResult {
        val parsed = parseAndSanitizeHapticVaultBackupJson(rawJson).getOrElse { err ->
            return HapticVaultRestoreResult.InvalidPayload(
                err.message ?: "Invalid Haptic Cloud Vault JSON snapshot"
            )
        }

        var newlyAddedCount = 0
        var updatedExistingCount = 0
        var finalRhythmTotal = 0
        var finalSelectedId = ""

        val applyTransform: (HapticLightConfig) -> HapticLightConfig = { current ->
            val mergedById = LinkedHashMap<String, CustomHapticRhythm>()
            current.customRhythmLibrary.forEach { existing ->
                mergedById[existing.id] = existing
            }
            parsed.customRhythms.forEach { incoming ->
                if (mergedById.containsKey(incoming.id)) {
                    updatedExistingCount++
                } else {
                    newlyAddedCount++
                }
                mergedById[incoming.id] = incoming
            }
            val mergedList = mergedById.values.toList().takeLast(HapticLightConfig.MAX_CUSTOM_RHYTHMS)
            finalRhythmTotal = mergedList.size

            val mergedOffsets = current.deviceHapticOffsetProfiles.toMutableMap()
            parsed.deviceOffsetProfiles.forEach { (k, profile) ->
                mergedOffsets[k] = profile.copy(
                    latencyOffsetMs = profile.latencyOffsetMs.coerceIn(
                        HapticLightConfig.MIN_VAULT_TOTAL_OFFSET_MS,
                        HapticLightConfig.MAX_VAULT_TOTAL_OFFSET_MS
                    )
                )
            }

            val resolvedSelectedId = when {
                parsed.selectedCustomRhythmId.isNotBlank() &&
                    mergedList.any { it.id == parsed.selectedCustomRhythmId } -> parsed.selectedCustomRhythmId
                current.selectedCustomWakeRhythmId.isNotBlank() &&
                    mergedList.any { it.id == current.selectedCustomWakeRhythmId } -> current.selectedCustomWakeRhythmId
                else -> mergedList.firstOrNull()?.id.orEmpty()
            }
            finalSelectedId = resolvedSelectedId

            val hwTarget = com.example.profile.HardwareTargetKey.detectFromBuild(
                smallestScreenWidthDp = context.resources?.configuration?.smallestScreenWidthDp ?: 412
            )
            val matchedHwProfile = mergedOffsets[hwTarget.name]
            val nextSyncOffset = matchedHwProfile?.latencyOffsetMs?.coerceIn(
                HapticLightConfig.MIN_AUDIO_SYNC_OFFSET_MS,
                HapticLightConfig.MAX_AUDIO_SYNC_OFFSET_MS
            ) ?: current.hapticAudioSyncOffsetMs

            current.copy(
                customRhythmLibrary = mergedList,
                selectedCustomWakeRhythmId = resolvedSelectedId,
                useCustomWakeHapticPattern = resolvedSelectedId.isNotBlank() || current.useCustomWakeHapticPattern,
                deviceHapticOffsetProfiles = mergedOffsets,
                hapticAudioSyncOffsetMs = nextSyncOffset
            )
        }

        if (persistToDataStore) {
            updateConfigAsync(context, applyTransform)
        } else {
            val next = normalizeConfig(applyTransform(_configState.value))
            _configState.value = next
            isInitialized = true
        }

        runCatching {
            resolveHapticVaultCacheFile(context).writeText(rawJson)
        }

        return HapticVaultRestoreResult.Success(
            restoredNewRhythmCount = newlyAddedCount,
            updatedExistingRhythmCount = updatedExistingCount,
            totalRhythmCount = finalRhythmTotal,
            restoredOffsetProfileCount = parsed.deviceOffsetProfiles.size,
            selectedCustomRhythmId = finalSelectedId,
            payload = parsed
        )
    }

    suspend fun resetToDefaults(context: Context): HapticLightConfig {
        return saveConfig(context, HapticLightConfig())
    }

    fun resetForTest() {
        isInitialized = false
        _configState.value = HapticLightConfig()
    }

    private fun normalizeConfig(config: HapticLightConfig): HapticLightConfig {
        return config.copy(
            vibrationIntensity = config.vibrationIntensity.coerceIn(
                HapticLightConfig.MIN_SLIDER_VALUE,
                HapticLightConfig.MAX_SLIDER_VALUE
            ),
            lightBrightness = config.lightBrightness.coerceIn(
                HapticLightConfig.MIN_SLIDER_VALUE,
                HapticLightConfig.MAX_SLIDER_VALUE
            ),
            selectedPatternId = HapticPatternPreset.fromId(config.selectedPatternId).id,
            selectedLightColorId = LightColorChoice.fromId(config.selectedLightColorId).id,
            activeVividPatternId = HapticPatternPreset.fromId(config.activeVividPatternId).id,
            activeVividColorId = LightColorChoice.fromId(config.activeVividColorId).id,
            wakeWordPatternSetId = WakeWordPatternSet.fromId(config.wakeWordPatternSetId).id,
            hapticProfileId = HapticProfilePreset.fromId(config.hapticProfileId).id,
            hapticAudioSyncOffsetMs = config.hapticAudioSyncOffsetMs.coerceIn(
                HapticLightConfig.MIN_AUDIO_SYNC_OFFSET_MS,
                HapticLightConfig.MAX_AUDIO_SYNC_OFFSET_MS
            ),
            hudNormX = if (config.hudNormX.isFinite()) config.hudNormX.coerceIn(0f, 1f) else HapticLightConfig.DEFAULT_HUD_NORM_X,
            hudNormY = if (config.hudNormY.isFinite()) config.hudNormY.coerceIn(0f, 1f) else HapticLightConfig.DEFAULT_HUD_NORM_Y,
            customRhythmLibrary = config.customRhythmLibrary.take(HapticLightConfig.MAX_CUSTOM_RHYTHMS),
            colorLinks = HapticLightConfig.defaultColorLinks() + config.colorLinks,
            generalElementLinks = HapticLightConfig.defaultGeneralElementLinks() + config.generalElementLinks
        )
    }

    private fun pickNextVividPair(
        current: HapticLightConfig,
        random: Random
    ): Pair<LightColorChoice, HapticPatternPreset> {
        val colors = LightColorChoice.entries
        val patterns = HapticPatternPreset.entries
        val colorPool = colors.filter { it.id != current.activeVividColorId }.ifEmpty { colors }
        val patternPool = patterns.filter { it.id != current.activeVividPatternId }.ifEmpty { patterns }
        val nextColor = colorPool[random.nextInt(colorPool.size)]
        val nextPattern = patternPool[random.nextInt(patternPool.size)]
        return nextColor to nextPattern
    }

    private fun buildAutoSyncedOverrides(
        existingOverrides: Map<String, WakeWordHapticOverride>,
        patternSet: WakeWordPatternSet,
        knownWakeWords: List<String>
    ): Map<String, WakeWordHapticOverride> {
        val result = existingOverrides.toMutableMap()
        val combinedWords = (listOf("Hey Gemini", "Okay Gemini", "Gemini Assistant") + knownWakeWords)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }

        for (word in combinedWords) {
            val key = word.lowercase()
            val existing = result[key]
            if (existing?.isCustomOverride == true) {
                continue
            }
            val (patternId, colorId) = patternSet.resolveForWakeWord(word)
            result[key] = WakeWordHapticOverride(
                wakeWord = word,
                patternId = patternId,
                lightColorId = colorId,
                isCustomOverride = false
            )
        }
        return result
    }

    private fun encodeColorLinksJson(links: Map<String, ColorPatternWakeLink>): String {
        val root = JSONObject()
        links.forEach { (key, value) ->
            root.put(
                key,
                JSONObject()
                    .put("lightColorId", value.lightColorId)
                    .put("patternId", value.patternId)
                    .put("linkedWakeWord", value.linkedWakeWord)
            )
        }
        return root.toString()
    }

    private fun decodeColorLinksJson(raw: String): Map<String, ColorPatternWakeLink> {
        val root = JSONObject(raw)
        val out = LinkedHashMap<String, ColorPatternWakeLink>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val obj = root.optJSONObject(key) ?: continue
            val colorId = LightColorChoice.fromId(obj.optString("lightColorId", key)).id
            val patternId = HapticPatternPreset.fromId(obj.optString("patternId")).id
            val linkedWake = obj.optString("linkedWakeWord", "")
            out[key] = ColorPatternWakeLink(
                lightColorId = colorId,
                patternId = patternId,
                linkedWakeWord = linkedWake
            )
        }
        return out
    }

    private fun encodeWakeOverridesJson(overrides: Map<String, WakeWordHapticOverride>): String {
        val root = JSONObject()
        overrides.forEach { (key, value) ->
            root.put(
                key,
                JSONObject()
                    .put("wakeWord", value.wakeWord)
                    .put("patternId", value.patternId)
                    .put("lightColorId", value.lightColorId)
                    .put("isCustomOverride", value.isCustomOverride)
            )
        }
        return root.toString()
    }

    private fun decodeWakeOverridesJson(raw: String): Map<String, WakeWordHapticOverride> {
        val root = JSONObject(raw)
        val out = LinkedHashMap<String, WakeWordHapticOverride>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val obj = root.optJSONObject(key) ?: continue
            val wakeWord = obj.optString("wakeWord", key)
            val patternId = HapticPatternPreset.fromId(obj.optString("patternId")).id
            val colorId = LightColorChoice.fromId(obj.optString("lightColorId")).id
            val isCustom = obj.optBoolean("isCustomOverride", true)
            out[key] = WakeWordHapticOverride(
                wakeWord = wakeWord,
                patternId = patternId,
                lightColorId = colorId,
                isCustomOverride = isCustom
            )
        }
        return out
    }

    private fun encodeGeneralLinksJson(links: Map<String, GeneralElementLink>): String {
        val root = JSONObject()
        links.forEach { (key, value) ->
            root.put(
                key,
                JSONObject()
                    .put("elementId", value.elementId)
                    .put("patternId", value.patternId)
                    .put("lightColorId", value.lightColorId)
                    .put("linkedWakeWord", value.linkedWakeWord)
            )
        }
        return root.toString()
    }

    private fun decodeGeneralLinksJson(raw: String): Map<String, GeneralElementLink> {
        val root = JSONObject(raw)
        val out = LinkedHashMap<String, GeneralElementLink>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val obj = root.optJSONObject(key) ?: continue
            val elementId = obj.optString("elementId", key)
            val patternId = HapticPatternPreset.fromId(obj.optString("patternId")).id
            val colorId = LightColorChoice.fromId(obj.optString("lightColorId")).id
            val linkedWake = obj.optString("linkedWakeWord", "")
            out[key] = GeneralElementLink(
                elementId = elementId,
                patternId = patternId,
                lightColorId = colorId,
                linkedWakeWord = linkedWake
            )
        }
        return out
    }

    private fun encodeCustomWaveformJson(timings: List<Long>, amplitudes: List<Int>): String {
        val count = minOf(timings.size, amplitudes.size)
        val tArr = org.json.JSONArray()
        val aArr = org.json.JSONArray()
        for (i in 0 until count) {
            tArr.put(timings[i])
            aArr.put(amplitudes[i])
        }
        return JSONObject()
            .put("timingsMs", tArr)
            .put("amplitudes", aArr)
            .toString()
    }

    private fun decodeCustomWaveformJson(raw: String): Pair<List<Long>, List<Int>> {
        if (raw.isBlank()) return emptyList<Long>() to emptyList<Int>()
        val obj = JSONObject(raw)
        val tArr = obj.optJSONArray("timingsMs") ?: return emptyList<Long>() to emptyList<Int>()
        val aArr = obj.optJSONArray("amplitudes") ?: return emptyList<Long>() to emptyList<Int>()
        val count = minOf(tArr.length(), aArr.length())
        val timings = ArrayList<Long>(count)
        val amps = ArrayList<Int>(count)
        for (i in 0 until count) {
            timings.add(tArr.optLong(i, 0L).coerceIn(0L, 2500L))
            amps.add(aArr.optInt(i, 0).coerceIn(0, 255))
        }
        return timings to amps
    }

    private fun encodeCustomRhythmLibraryJson(rhythms: List<CustomHapticRhythm>): String {
        val arr = org.json.JSONArray()
        rhythms.take(HapticLightConfig.MAX_CUSTOM_RHYTHMS).forEach { r ->
            val intervalsArr = org.json.JSONArray()
            r.tapIntervalsMs.forEach { intervalsArr.put(it) }
            val timingsArr = org.json.JSONArray()
            val ampsArr = org.json.JSONArray()
            val count = minOf(r.timingsMs.size, r.amplitudes.size)
            for (i in 0 until count) {
                timingsArr.put(r.timingsMs[i])
                ampsArr.put(r.amplitudes[i])
            }
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("name", r.name)
                    .put("tapIntervalsMs", intervalsArr)
                    .put("timingsMs", timingsArr)
                    .put("amplitudes", ampsArr)
                    .put("createdAtMs", r.createdAtMs)
            )
        }
        return arr.toString()
    }

    private fun decodeCustomRhythmLibraryJson(raw: String): List<CustomHapticRhythm> {
        if (raw.isBlank()) return emptyList()
        val arr = org.json.JSONArray(raw)
        val out = ArrayList<CustomHapticRhythm>(arr.length())
        for (idx in 0 until arr.length()) {
            val obj = arr.optJSONObject(idx) ?: continue
            val id = obj.optString("id").trim()
            if (id.isEmpty()) continue
            val name = obj.optString("name", "Custom Rhythm").trim().ifBlank { "Custom Rhythm" }
            val intervalsArr = obj.optJSONArray("tapIntervalsMs")
            val intervals = ArrayList<Long>(intervalsArr?.length() ?: 0)
            if (intervalsArr != null) {
                for (i in 0 until intervalsArr.length()) {
                    intervals.add(intervalsArr.optLong(i, 120L).coerceIn(18L, 2500L))
                }
            }
            val tArr = obj.optJSONArray("timingsMs") ?: continue
            val aArr = obj.optJSONArray("amplitudes") ?: continue
            val count = minOf(tArr.length(), aArr.length())
            if (count < 2) continue
            val timings = ArrayList<Long>(count)
            val amps = ArrayList<Int>(count)
            for (i in 0 until count) {
                timings.add(tArr.optLong(i, 0L).coerceIn(0L, 2500L))
                amps.add(aArr.optInt(i, 0).coerceIn(0, 255))
            }
            out.add(
                CustomHapticRhythm(
                    id = id,
                    name = name,
                    tapIntervalsMs = intervals,
                    timingsMs = timings,
                    amplitudes = amps,
                    createdAtMs = obj.optLong("createdAtMs", 0L)
                )
            )
        }
        return out.take(HapticLightConfig.MAX_CUSTOM_RHYTHMS)
    }

    private fun encodeDeviceOffsetProfilesJson(profiles: Map<String, DeviceHapticOffsetProfile>): String {
        val root = JSONObject()
        profiles.forEach { (key, p) ->
            root.put(
                key,
                JSONObject()
                    .put("profileKey", p.profileKey)
                    .put("deviceDisplayName", p.deviceDisplayName)
                    .put("hardwareTargetName", p.hardwareTargetName)
                    .put("audioRouteTag", p.audioRouteTag)
                    .put("latencyOffsetMs", p.latencyOffsetMs)
                    .put("calibrationSource", p.calibrationSource)
                    .put("aiSummary", p.aiSummary)
                    .put("updatedAtMs", p.updatedAtMs)
            )
        }
        return root.toString()
    }

    private fun decodeDeviceOffsetProfilesJson(raw: String): Map<String, DeviceHapticOffsetProfile> {
        if (raw.isBlank()) return emptyMap()
        val root = JSONObject(raw)
        val out = LinkedHashMap<String, DeviceHapticOffsetProfile>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val obj = root.optJSONObject(key) ?: continue
            val cleanKey = obj.optString("profileKey", key).trim().uppercase()
            if (cleanKey.isEmpty()) continue
            val clampedOffset = obj.optInt("latencyOffsetMs", HapticLightConfig.DEFAULT_AUDIO_SYNC_OFFSET_MS)
                .coerceIn(HapticLightConfig.MIN_AUDIO_SYNC_OFFSET_MS, HapticLightConfig.MAX_AUDIO_SYNC_OFFSET_MS)
            out[cleanKey] = DeviceHapticOffsetProfile(
                profileKey = cleanKey,
                deviceDisplayName = obj.optString("deviceDisplayName", cleanKey),
                hardwareTargetName = obj.optString("hardwareTargetName", cleanKey),
                audioRouteTag = obj.optString("audioRouteTag", "BUILTIN_SPEAKER"),
                latencyOffsetMs = clampedOffset,
                calibrationSource = obj.optString("calibrationSource", "MANUAL_WIZARD"),
                aiSummary = obj.optString("aiSummary", ""),
                updatedAtMs = obj.optLong("updatedAtMs", 0L)
            )
        }
        return out
    }
}
