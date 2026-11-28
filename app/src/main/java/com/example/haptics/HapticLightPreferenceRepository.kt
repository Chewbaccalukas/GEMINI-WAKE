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
        val loaded = observeFromDataStore(appContext).first()
        _configState.value = loaded
        isInitialized = true
        return loaded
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
                    lightBorderPulseOnVoice = prefs[LIGHT_BORDER_PULSE_ON_VOICE_PREF] ?: true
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
}
