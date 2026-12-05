package com.example.util

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.profile.AcousticProfileSlot
import com.example.profile.AcousticProfileVaultManager
import com.example.voice.AiTuningOutcome
import com.example.voice.AiTuningStatus
import com.example.voice.WakeSensitivityAiTuner
import com.example.voice.WakeSensitivityConfig
import com.example.voice.WakeWordVoiceService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

/**
 * Top-level Jetpack DataStore<Preferences> delegate for storing the user's custom wake word configuration.
 */
val Context.wakeWordDataStore: DataStore<Preferences> by preferencesDataStore(
    name = WakeWordDataStoreManager.DATASTORE_NAME
)

/**
 * Snapshot of the custom wake word configuration stored in Jetpack [DataStore].
 */
data class CustomWakeWordDataStoreConfig(
    val phrase: String = WakeWordDataStoreManager.DEFAULT_CUSTOM_WAKE_WORD,
    val sensitivity: Float = WakeWordVoiceService.DEFAULT_CUSTOM_WAKE_SENSITIVITY,
    val targetChatId: Long? = null,
    val targetChatTitle: String? = null,
    val screenOffBatterySaverEnabled: Boolean = false,
    val updatedAtEpochMs: Long = 0L
)

data class SensitivityWizardPersistedState(
    val hasCompletedWizard: Boolean = false,
    val isDismissed: Boolean = false,
    val quietFloorDbfs: Float = -62.0f,
    val noisyFloorDbfs: Float = -38.0f,
    val suggestedBiasOffset: Float = 0.0f,
    val completedAtEpochMs: Long = 0L
) {
    val shouldAutoLaunchAtInstall: Boolean
        get() = !hasCompletedWizard && !isDismissed

    val shouldShowUnconfiguredCard: Boolean
        get() = !hasCompletedWizard && !isDismissed
}

/**
 * Manages persisting and observing the user's custom wake word in Jetpack [DataStore] (`Preferences`),
 * while keeping [AppSettingsManager] and [WakeWordVoiceService] synchronized for immediate recognition.
 */
object WakeWordDataStoreManager {

    const val DATASTORE_NAME = "wake_word_preferences"
    const val DEFAULT_CUSTOM_WAKE_WORD = "Hey Gemini"
    const val DEFAULT_WAKE_WORD_SENSITIVITY = 0.78f

    val KEY_CUSTOM_WAKE_WORD_PHRASE = stringPreferencesKey("custom_wake_word_phrase")
    val KEY_VOICE_SENSITIVITY = floatPreferencesKey("voice_sensitivity")
    val KEY_CUSTOM_WAKE_WORD_SENSITIVITY = floatPreferencesKey("custom_wake_word_sensitivity")
    val KEY_WAKE_WORD_DETECTION_SENSITIVITY = floatPreferencesKey("wake_word_detection_sensitivity")
    val KEY_SCREEN_OFF_BATTERY_SAVER_ENABLED = booleanPreferencesKey("screen_off_battery_saver_enabled")
    val KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_ID = longPreferencesKey("custom_wake_word_target_chat_id")
    val KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_TITLE = stringPreferencesKey("custom_wake_word_target_chat_title")
    val KEY_SELECTED_FIRESTORE_WAKE_CHAT_DOC_ID = stringPreferencesKey("selected_firestore_wake_chat_doc_id")
    val KEY_SELECTED_FIRESTORE_WAKE_CHAT_TITLE = stringPreferencesKey("selected_firestore_wake_chat_title")
    val KEY_CUSTOM_WAKE_WORD_UPDATED_AT_MS = longPreferencesKey("custom_wake_word_updated_at_ms")

    // AI-Assisted & Manual STT/VAD Sensitivity Threshold Configuration Keys (DataStore)
    val KEY_AI_AUTO_SENSITIVITY_ENABLED = booleanPreferencesKey("ai_auto_sensitivity_enabled")
    val KEY_MANUAL_SENSITIVITY_THRESHOLD = floatPreferencesKey("manual_sensitivity_threshold")
    val KEY_AI_TARGET_SENSITIVITY = floatPreferencesKey("ai_target_sensitivity")
    val KEY_AI_SENSITIVITY_BIAS_OFFSET = floatPreferencesKey("ai_sensitivity_bias_offset")
    val KEY_LAST_WORKING_CALIBRATED_SENSITIVITY = floatPreferencesKey("last_working_calibrated_sensitivity")
    val KEY_AI_SENSITIVITY_STATUS = stringPreferencesKey("ai_sensitivity_status")
    val KEY_AI_SENSITIVITY_REASONING = stringPreferencesKey("ai_sensitivity_reasoning")
    val KEY_AI_SENSITIVITY_CALIBRATED_AT_MS = longPreferencesKey("ai_sensitivity_calibrated_at_ms")
    val KEY_AI_SENSITIVITY_FAILURE_MSG = stringPreferencesKey("ai_sensitivity_failure_msg")

    // AI Sensitivity Calibration Wizard Persistence Keys (DataStore + Sync Mirror; ZERO Room v29 edits)
    val KEY_HAS_COMPLETED_SENSITIVITY_WIZARD = booleanPreferencesKey("has_completed_sensitivity_wizard")
    val KEY_SENSITIVITY_WIZARD_DISMISSED = booleanPreferencesKey("sensitivity_wizard_dismissed")
    val KEY_WIZARD_QUIET_FLOOR_DBFS = floatPreferencesKey("wizard_quiet_floor_dbfs")
    val KEY_WIZARD_NOISY_FLOOR_DBFS = floatPreferencesKey("wizard_noisy_floor_dbfs")
    val KEY_WIZARD_SUGGESTED_BIAS_OFFSET = floatPreferencesKey("wizard_suggested_bias_offset")
    val KEY_WIZARD_COMPLETED_AT_MS = longPreferencesKey("wizard_completed_at_ms")
    private const val WIZARD_SYNC_PREFS_NAME = "wake_sensitivity_wizard_prefs"

    private val _customWakeWordState = MutableStateFlow(DEFAULT_CUSTOM_WAKE_WORD)
    val customWakeWordState: StateFlow<String> = _customWakeWordState.asStateFlow()

    private val _wakeWordSensitivityState = MutableStateFlow(DEFAULT_WAKE_WORD_SENSITIVITY)
    val wakeWordSensitivityState: StateFlow<Float> = _wakeWordSensitivityState.asStateFlow()

    /**
     * Reactive [StateFlow] of the user-adjustable Voice Sensitivity threshold (`0.50f..0.98f`)
     * backed by Jetpack [DataStore].
     */
    val voiceSensitivityState: StateFlow<Float>
        get() = wakeWordSensitivityState

    private val _wakeSensitivityConfigState = MutableStateFlow(WakeSensitivityConfig())
    val wakeSensitivityConfigState: StateFlow<WakeSensitivityConfig> = _wakeSensitivityConfigState.asStateFlow()

    private val _sensitivityWizardPersistedState = MutableStateFlow(SensitivityWizardPersistedState())
    val sensitivityWizardPersistedState: StateFlow<SensitivityWizardPersistedState> =
        _sensitivityWizardPersistedState.asStateFlow()

    private val _screenOffBatterySaverState = MutableStateFlow(false)
    val screenOffBatterySaverState: StateFlow<Boolean> = _screenOffBatterySaverState.asStateFlow()

    private val _selectedWakeTargetChatIdState = MutableStateFlow<Long?>(null)
    val selectedWakeTargetChatIdState: StateFlow<Long?> = _selectedWakeTargetChatIdState.asStateFlow()

    private val _selectedWakeTargetChatTitleState = MutableStateFlow<String?>(null)
    val selectedWakeTargetChatTitleState: StateFlow<String?> = _selectedWakeTargetChatTitleState.asStateFlow()

    private val _selectedWakeTargetDocIdState = MutableStateFlow<String?>(null)
    val selectedWakeTargetDocIdState: StateFlow<String?> = _selectedWakeTargetDocIdState.asStateFlow()

    private val _customWakeWordConfigState = MutableStateFlow(CustomWakeWordDataStoreConfig())
    val customWakeWordConfigState: StateFlow<CustomWakeWordDataStoreConfig> = _customWakeWordConfigState.asStateFlow()

    private val dataStoreLock = Any()
    @Volatile
    private var sharedDataStore: DataStore<Preferences>? = null
    @Volatile
    private var sharedDataStoreBasePath: String? = null

    private fun resolveDataStore(context: Context): DataStore<Preferences> {
        val appContext = context.applicationContext ?: context
        val basePath = runCatching { appContext.filesDir?.absolutePath }.getOrNull().orEmpty()
        sharedDataStore?.let { cached ->
            if (sharedDataStoreBasePath == basePath) {
                return cached
            }
        }
        return synchronized(dataStoreLock) {
            val existing = sharedDataStore
            if (existing != null && sharedDataStoreBasePath == basePath) {
                existing
            } else {
                appContext.wakeWordDataStore.also { created ->
                    sharedDataStore = created
                    sharedDataStoreBasePath = basePath
                }
            }
        }
    }

    /**
     * Observes the custom wake word phrase from Jetpack [DataStore].
     */
    fun observeCustomWakeWord(context: Context): Flow<String> {
        val appContext = context.applicationContext ?: context
        return resolveDataStore(appContext).data
            .catch { exception ->
                if (exception is IOException) {
                    emit(emptyPreferences())
                } else {
                    emit(emptyPreferences())
                }
            }
            .map { preferences ->
                val phrase = preferences[KEY_CUSTOM_WAKE_WORD_PHRASE]
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: _customWakeWordState.value.takeIf { it.isNotBlank() }
                    ?: AppSettingsManager.getCustomWakeWordPhrase(appContext)
                _customWakeWordState.value = phrase
                phrase
            }
            .distinctUntilChanged()
    }

    /**
     * Observes the user-adjustable Voice Sensitivity threshold (`0.50f..0.98f`) for wake-word detection
     * from Jetpack [DataStore].
     */
    fun observeVoiceSensitivity(context: Context): Flow<Float> = observeWakeWordSensitivity(context)

    /**
     * Observes the wake word detection sensitivity threshold (`0.50f..0.98f`) from Jetpack [DataStore].
     */
    fun observeWakeWordSensitivity(context: Context): Flow<Float> {
        val appContext = context.applicationContext ?: context
        return resolveDataStore(appContext).data
            .catch { _ ->
                emit(emptyPreferences())
            }
            .map { preferences ->
                val sensitivity = (preferences[KEY_VOICE_SENSITIVITY]
                    ?: preferences[KEY_WAKE_WORD_DETECTION_SENSITIVITY]
                    ?: preferences[KEY_CUSTOM_WAKE_WORD_SENSITIVITY]
                    ?: AppSettingsManager.getCustomWakeWordSensitivity(appContext)).coerceIn(0.50f, 0.98f)
                _wakeWordSensitivityState.value = sensitivity
                sensitivity
            }
            .distinctUntilChanged()
    }

    /**
     * Observes the full [CustomWakeWordDataStoreConfig] from Jetpack [DataStore].
     */
    fun observeCustomWakeWordConfig(context: Context): Flow<CustomWakeWordDataStoreConfig> {
        val appContext = context.applicationContext ?: context
        return resolveDataStore(appContext).data
            .catch { _ ->
                emit(emptyPreferences())
            }
            .map { preferences ->
                val phrase = preferences[KEY_CUSTOM_WAKE_WORD_PHRASE]
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: AppSettingsManager.getCustomWakeWordPhrase(appContext)
                val sensitivity = (preferences[KEY_VOICE_SENSITIVITY]
                    ?: preferences[KEY_WAKE_WORD_DETECTION_SENSITIVITY]
                    ?: preferences[KEY_CUSTOM_WAKE_WORD_SENSITIVITY]
                    ?: AppSettingsManager.getCustomWakeWordSensitivity(appContext)).coerceIn(0.50f, 0.98f)
                val targetChatId = (preferences[KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_ID]?.takeIf { it > 0L }
                    ?: if (preferences.contains(KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_ID)) null else AppSettingsManager.getCustomWakeWordTargetChatId(appContext))
                val targetChatTitle = (preferences[KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_TITLE]
                    ?: preferences[KEY_SELECTED_FIRESTORE_WAKE_CHAT_TITLE]
                    ?: AppSettingsManager.getCustomWakeWordTargetChatTitle(appContext))
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                val screenOffSaver = preferences[KEY_SCREEN_OFF_BATTERY_SAVER_ENABLED]
                    ?: AppSettingsManager.isScreenOffBatterySaverEnabled(appContext)
                val updatedAt = preferences[KEY_CUSTOM_WAKE_WORD_UPDATED_AT_MS] ?: 0L
                val config = CustomWakeWordDataStoreConfig(
                    phrase = phrase,
                    sensitivity = sensitivity,
                    targetChatId = targetChatId,
                    targetChatTitle = targetChatTitle,
                    screenOffBatterySaverEnabled = screenOffSaver,
                    updatedAtEpochMs = updatedAt
                )
                _customWakeWordState.value = phrase
                _wakeWordSensitivityState.value = sensitivity
                _selectedWakeTargetChatIdState.value = targetChatId
                _selectedWakeTargetChatTitleState.value = targetChatTitle
                _screenOffBatterySaverState.value = screenOffSaver
                _customWakeWordConfigState.value = config
                config
            }
            .distinctUntilChanged { old, new ->
                old.phrase == new.phrase &&
                    old.sensitivity == new.sensitivity &&
                    old.targetChatId == new.targetChatId &&
                    old.targetChatTitle == new.targetChatTitle &&
                    old.screenOffBatterySaverEnabled == new.screenOffBatterySaverEnabled
            }
    }

    /**
     * Persists the user-adjustable Voice Sensitivity threshold (`0.50f..0.98f`) for wake-word detection
     * into Jetpack [DataStore] and synchronizes it with [AppSettingsManager], [WakeWordVoiceService],
     * and [com.example.voice.LocalKeywordSpotterEngine].
     */
    suspend fun saveVoiceSensitivity(
        context: Context,
        sensitivity: Float
    ): Float = saveWakeWordSensitivity(context, sensitivity)

    /**
     * Persists the wake word detection sensitivity threshold (`0.50f..0.98f`) into Jetpack [DataStore]
     * and synchronizes it with [AppSettingsManager] and [WakeWordVoiceService].
     */
    suspend fun saveWakeWordSensitivity(
        context: Context,
        sensitivity: Float
    ): Float {
        val appContext = context.applicationContext ?: context
        val coercedSensitivity = sensitivity.coerceIn(0.50f, 0.98f)
        val now = System.currentTimeMillis()
        var currentPhrase = _customWakeWordState.value
        var currentChatId = _customWakeWordConfigState.value.targetChatId

        runCatching {
            kotlinx.coroutines.withTimeoutOrNull(1500L) {
                resolveDataStore(appContext).edit { preferences ->
                    preferences[KEY_VOICE_SENSITIVITY] = coercedSensitivity
                    preferences[KEY_WAKE_WORD_DETECTION_SENSITIVITY] = coercedSensitivity
                    preferences[KEY_CUSTOM_WAKE_WORD_SENSITIVITY] = coercedSensitivity
                    preferences[KEY_CUSTOM_WAKE_WORD_UPDATED_AT_MS] = now
                    currentPhrase = preferences[KEY_CUSTOM_WAKE_WORD_PHRASE]
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                        ?: currentPhrase
                    currentChatId = preferences[KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_ID]?.takeIf { it > 0L }
                        ?: currentChatId
                }
            }
        }

        _wakeWordSensitivityState.value = coercedSensitivity
        _customWakeWordConfigState.value = _customWakeWordConfigState.value.copy(
            phrase = currentPhrase,
            sensitivity = coercedSensitivity,
            targetChatId = currentChatId,
            updatedAtEpochMs = now
        )

        AppSettingsManager.saveCustomWakeWordSensitivity(
            context = appContext,
            sensitivity = coercedSensitivity
        )
        com.example.voice.LocalKeywordSpotterEngine.syncConfiguration(
            customWakePhrase = currentPhrase,
            sensitivityThreshold = coercedSensitivity,
            targetChatId = currentChatId
        )
        LocalSettingsAndVoiceStore.updateAndPersist(appContext) { state ->
            state.copy(
                autoCalibration = state.autoCalibration.copy(
                    micGainSensitivity = coercedSensitivity,
                    wakeSensitivityThreshold = coercedSensitivity
                )
            )
        }
        return coercedSensitivity
    }

    /**
     * Reads the current Voice Sensitivity threshold (`0.50f..0.98f`) from Jetpack [DataStore].
     */
    suspend fun getVoiceSensitivity(context: Context): Float = getWakeWordSensitivity(context)

    /**
     * Reads the current wake word detection sensitivity threshold from Jetpack [DataStore].
     */
    suspend fun getWakeWordSensitivity(context: Context): Float {
        return kotlinx.coroutines.withTimeoutOrNull(1500L) {
            observeWakeWordSensitivity(context).first()
        } ?: _wakeWordSensitivityState.value
    }

    /**
     * Observes the complete [WakeSensitivityConfig] (AI auto-adjust toggle, manual threshold,
     * AI target, bias offset, last working calibrated threshold, and diagnostic reasoning)
     * from Jetpack [DataStore].
     */
    fun observeWakeSensitivityConfig(context: Context): Flow<WakeSensitivityConfig> {
        val appContext = context.applicationContext ?: context
        val dataStoreFlow = resolveDataStore(appContext).data
            .catch { _ ->
                emit(emptyPreferences())
            }
            .map { preferences ->
                val currentMem = _wakeSensitivityConfigState.value
                val hasConfigKeys = preferences.contains(KEY_AI_AUTO_SENSITIVITY_ENABLED) ||
                    preferences.contains(KEY_MANUAL_SENSITIVITY_THRESHOLD) ||
                    preferences.contains(KEY_AI_TARGET_SENSITIVITY)
                if (!hasConfigKeys && currentMem != WakeSensitivityConfig()) {
                    return@map currentMem
                }
                val legacySens = (preferences[KEY_VOICE_SENSITIVITY]
                    ?: preferences[KEY_WAKE_WORD_DETECTION_SENSITIVITY]
                    ?: preferences[KEY_CUSTOM_WAKE_WORD_SENSITIVITY]
                    ?: AppSettingsManager.getWakeWordSensitivityThreshold(appContext))
                    .coerceIn(WakeSensitivityAiTuner.MIN_SENSITIVITY, WakeSensitivityAiTuner.MAX_SENSITIVITY)
                val manual = (preferences[KEY_MANUAL_SENSITIVITY_THRESHOLD] ?: legacySens)
                    .coerceIn(WakeSensitivityAiTuner.MIN_SENSITIVITY, WakeSensitivityAiTuner.MAX_SENSITIVITY)
                val aiAuto = preferences[KEY_AI_AUTO_SENSITIVITY_ENABLED] ?: currentMem.aiAutoEnabled
                val aiTarget = (preferences[KEY_AI_TARGET_SENSITIVITY] ?: legacySens)
                    .coerceIn(WakeSensitivityAiTuner.MIN_SENSITIVITY, WakeSensitivityAiTuner.MAX_SENSITIVITY)
                val bias = (preferences[KEY_AI_SENSITIVITY_BIAS_OFFSET] ?: 0.0f)
                    .coerceIn(WakeSensitivityAiTuner.MIN_BIAS_OFFSET, WakeSensitivityAiTuner.MAX_BIAS_OFFSET)
                val lastWorking = (preferences[KEY_LAST_WORKING_CALIBRATED_SENSITIVITY] ?: aiTarget)
                    .coerceIn(WakeSensitivityAiTuner.MIN_SENSITIVITY, WakeSensitivityAiTuner.MAX_SENSITIVITY)
                val rawStatus = preferences[KEY_AI_SENSITIVITY_STATUS]
                val status = AiTuningStatus.entries.firstOrNull { it.name == rawStatus }
                    ?: AiTuningStatus.IDLE
                val reasoning = preferences[KEY_AI_SENSITIVITY_REASONING].orEmpty()
                val calibratedAt = preferences[KEY_AI_SENSITIVITY_CALIBRATED_AT_MS] ?: 0L
                val failureMsg = preferences[KEY_AI_SENSITIVITY_FAILURE_MSG]?.takeIf { it.isNotBlank() }

                val config = WakeSensitivityConfig(
                    aiAutoEnabled = aiAuto,
                    manualThreshold = manual,
                    aiTargetThreshold = aiTarget,
                    aiBiasOffset = bias,
                    lastWorkingCalibratedThreshold = lastWorking,
                    tuningStatus = status,
                    lastReasoningSummary = reasoning,
                    lastCalibratedEpochMs = calibratedAt,
                    lastFailureMessage = failureMsg
                ).sanitized()
                if (currentMem.lastCalibratedEpochMs > calibratedAt && currentMem != WakeSensitivityConfig()) {
                    return@map currentMem
                }
                _wakeSensitivityConfigState.value = config
                val isDev = AcousticProfileVaultManager.activeVault.value.activeSlot == AcousticProfileSlot.DEVELOPER
                val effective = config.resolveEffectiveThreshold(isDev)
                _wakeWordSensitivityState.value = effective
                config
            }
        return kotlinx.coroutines.flow.merge(_wakeSensitivityConfigState, dataStoreFlow)
            .distinctUntilChanged()
    }

    /**
     * Persists [config] into Jetpack [DataStore] and propagates its resolved effective threshold
     * strictly to the single-engine STT/VAD runtime ([AppSettingsManager] & reactive state).
     */
    suspend fun saveWakeSensitivityConfig(
        context: Context,
        config: WakeSensitivityConfig,
        isDeveloperSlotActive: Boolean =
            AcousticProfileVaultManager.activeVault.value.activeSlot == AcousticProfileSlot.DEVELOPER
    ): WakeSensitivityConfig {
        val appContext = context.applicationContext ?: context
        val safeConfig = config.sanitized()
        val effective = safeConfig.resolveEffectiveThreshold(isDeveloperSlotActive)

        _wakeSensitivityConfigState.value = safeConfig
        _wakeWordSensitivityState.value = effective
        _customWakeWordConfigState.value = _customWakeWordConfigState.value.copy(
            sensitivity = effective,
            updatedAtEpochMs = System.currentTimeMillis()
        )
        AppSettingsManager.setWakeWordSensitivityThreshold(appContext, effective)
        AppSettingsManager.saveCustomWakeWordSensitivity(appContext, effective)

        runCatching {
            kotlinx.coroutines.withTimeoutOrNull(1000L) {
                resolveDataStore(appContext).edit { preferences ->
                    preferences[KEY_AI_AUTO_SENSITIVITY_ENABLED] = safeConfig.aiAutoEnabled
                    preferences[KEY_MANUAL_SENSITIVITY_THRESHOLD] = safeConfig.manualThreshold
                    preferences[KEY_AI_TARGET_SENSITIVITY] = safeConfig.aiTargetThreshold
                    preferences[KEY_AI_SENSITIVITY_BIAS_OFFSET] = safeConfig.aiBiasOffset
                    preferences[KEY_LAST_WORKING_CALIBRATED_SENSITIVITY] = safeConfig.lastWorkingCalibratedThreshold
                    preferences[KEY_AI_SENSITIVITY_STATUS] = safeConfig.tuningStatus.name
                    preferences[KEY_AI_SENSITIVITY_REASONING] = safeConfig.lastReasoningSummary
                    preferences[KEY_AI_SENSITIVITY_CALIBRATED_AT_MS] = safeConfig.lastCalibratedEpochMs
                    if (safeConfig.lastFailureMessage != null) {
                        preferences[KEY_AI_SENSITIVITY_FAILURE_MSG] = safeConfig.lastFailureMessage
                    } else {
                        preferences.remove(KEY_AI_SENSITIVITY_FAILURE_MSG)
                    }
                    preferences[KEY_VOICE_SENSITIVITY] = effective
                    preferences[KEY_WAKE_WORD_DETECTION_SENSITIVITY] = effective
                    preferences[KEY_CUSTOM_WAKE_WORD_SENSITIVITY] = effective
                }
            }
        }
        LocalSettingsAndVoiceStore.updateAndPersist(appContext) { state ->
            state.copy(
                autoCalibration = state.autoCalibration.copy(
                    micGainSensitivity = effective,
                    wakeSensitivityThreshold = effective,
                    lastChangeSummary = safeConfig.lastReasoningSummary
                )
            )
        }
        return safeConfig
    }

    /**
     * Toggles AI auto-adjust sensitivity on or off. When enabled, optionally runs a hybrid
     * on-device + Gemini calibration pass (retaining [WakeSensitivityConfig.lastWorkingCalibratedThreshold]
     * if offline or unavailable).
     */
    suspend fun setAiAutoSensitivityEnabled(
        context: Context,
        enabled: Boolean,
        runCalibrationNow: Boolean = true
    ): WakeSensitivityConfig {
        val appContext = context.applicationContext ?: context
        val current = _wakeSensitivityConfigState.value
        val updated = current.copy(
            aiAutoEnabled = enabled,
            tuningStatus = if (enabled && runCalibrationNow) AiTuningStatus.TUNING else if (!enabled) AiTuningStatus.IDLE else current.tuningStatus,
            lastFailureMessage = if (!enabled) null else current.lastFailureMessage
        ).sanitized()
        return if (enabled && runCalibrationNow) {
            _wakeSensitivityConfigState.value = updated
            runAiSensitivityCalibrationNow(appContext)
        } else {
            saveWakeSensitivityConfig(appContext, updated)
        }
    }

    /**
     * Handles mode-aware slider adjustments:
     * - When [isDeveloperSlotActive] is `true`: overrides AI, automatically turns `aiAutoEnabled` OFF,
     *   persists [sliderValue] as the direct manual/developer threshold, and updates the Developer vault slot.
     * - When `aiAutoEnabled` is `true` (standard slots): treats [sliderValue] as a bias offset
     *   (`-0.15f..+0.15f`) around `lastWorkingCalibratedThreshold`.
     * - When `aiAutoEnabled` is `false`: treats [sliderValue] as the direct manual threshold (`0.50f..0.98f`).
     */
    suspend fun applySensitivitySliderChange(
        context: Context,
        sliderValue: Float,
        isDeveloperSlotActive: Boolean =
            AcousticProfileVaultManager.activeVault.value.activeSlot == AcousticProfileSlot.DEVELOPER
    ): WakeSensitivityConfig {
        val appContext = context.applicationContext ?: context
        val current = _wakeSensitivityConfigState.value
        val nextConfig = when {
            isDeveloperSlotActive -> {
                val directThreshold = ((sliderValue.coerceIn(
                    WakeSensitivityAiTuner.MIN_SENSITIVITY,
                    WakeSensitivityAiTuner.MAX_SENSITIVITY
                ) * 100f).roundToInt() / 100f)
                AcousticProfileVaultManager.updateDeveloperSlotParameters(
                    context = appContext,
                    wakeSensitivity = directThreshold
                )
                current.copy(
                    aiAutoEnabled = false,
                    manualThreshold = directThreshold,
                    tuningStatus = AiTuningStatus.IDLE,
                    lastFailureMessage = null,
                    lastReasoningSummary = if (current.aiAutoEnabled) {
                        "Developer slider override applied (${(directThreshold * 100f).roundToInt()}%) — AI auto-adjust turned off."
                    } else {
                        current.lastReasoningSummary
                    }
                )
            }
            current.aiAutoEnabled -> {
                val clampedBias = ((sliderValue.coerceIn(
                    WakeSensitivityAiTuner.MIN_BIAS_OFFSET,
                    WakeSensitivityAiTuner.MAX_BIAS_OFFSET
                ) * 100f).roundToInt() / 100f)
                current.copy(aiBiasOffset = clampedBias)
            }
            else -> {
                val directThreshold = ((sliderValue.coerceIn(
                    WakeSensitivityAiTuner.MIN_SENSITIVITY,
                    WakeSensitivityAiTuner.MAX_SENSITIVITY
                ) * 100f).roundToInt() / 100f)
                current.copy(manualThreshold = directThreshold)
            }
        }
        return saveWakeSensitivityConfig(
            context = appContext,
            config = nextConfig,
            isDeveloperSlotActive = isDeveloperSlotActive
        )
    }

    suspend fun resetAiSensitivityBias(context: Context): WakeSensitivityConfig {
        val current = _wakeSensitivityConfigState.value
        return saveWakeSensitivityConfig(
            context = context,
            config = current.copy(aiBiasOffset = 0.0f)
        )
    }

    /**
     * Executes a hybrid On-Device Acoustic Rules + Gemini calibration pass and persists the result.
     * If offline or if Gemini inference fails/times out, holds [WakeSensitivityConfig.lastWorkingCalibratedThreshold].
     */
    suspend fun runAiSensitivityCalibrationNow(context: Context): WakeSensitivityConfig {
        val appContext = context.applicationContext ?: context
        val before = _wakeSensitivityConfigState.value
        _wakeSensitivityConfigState.value = before.copy(
            tuningStatus = AiTuningStatus.TUNING,
            lastFailureMessage = null
        )

        val digest = WakeSensitivityAiTuner.buildTelemetryDigest(appContext, before)
        val outcome = WakeSensitivityAiTuner.tuneSensitivity(digest)
        val nowMs = System.currentTimeMillis()
        val updated = when (outcome) {
            is AiTuningOutcome.Success -> before.copy(
                aiTargetThreshold = outcome.recommendedThreshold,
                lastWorkingCalibratedThreshold = outcome.recommendedThreshold,
                tuningStatus = AiTuningStatus.AI_APPLIED,
                lastReasoningSummary = outcome.reasoningSummary,
                lastCalibratedEpochMs = nowMs,
                lastFailureMessage = null
            )
            is AiTuningOutcome.HeldLastKnownGood -> before.copy(
                lastWorkingCalibratedThreshold = outcome.heldThreshold,
                tuningStatus = outcome.status,
                lastFailureMessage = outcome.reasonMessage,
                lastReasoningSummary = outcome.reasonMessage
            )
        }
        return saveWakeSensitivityConfig(appContext, updated)
    }

    private fun wizardPrefs(context: Context) =
        (context.applicationContext ?: context).getSharedPreferences(WIZARD_SYNC_PREFS_NAME, Context.MODE_PRIVATE)

    fun refreshSensitivityWizardPersistedStateSync(context: Context): SensitivityWizardPersistedState {
        val sp = wizardPrefs(context)
        val snapshot = SensitivityWizardPersistedState(
            hasCompletedWizard = sp.getBoolean("has_completed", false),
            isDismissed = sp.getBoolean("is_dismissed", false),
            quietFloorDbfs = sp.getFloat("quiet_floor_dbfs", -62.0f).let { if (it.isFinite()) it else -62.0f },
            noisyFloorDbfs = sp.getFloat("noisy_floor_dbfs", -38.0f).let { if (it.isFinite()) it else -38.0f },
            suggestedBiasOffset = sp.getFloat("suggested_bias_offset", 0.0f).let {
                if (it.isFinite()) it.coerceIn(WakeSensitivityAiTuner.MIN_BIAS_OFFSET, WakeSensitivityAiTuner.MAX_BIAS_OFFSET) else 0.0f
            },
            completedAtEpochMs = sp.getLong("completed_at_ms", 0L)
        )
        _sensitivityWizardPersistedState.value = snapshot
        return snapshot
    }

    fun observeSensitivityWizardState(context: Context): Flow<SensitivityWizardPersistedState> {
        val appContext = context.applicationContext ?: context
        refreshSensitivityWizardPersistedStateSync(appContext)
        val dataStoreFlow = resolveDataStore(appContext).data
            .catch { emit(emptyPreferences()) }
            .map { prefs ->
                val syncSnapshot = refreshSensitivityWizardPersistedStateSync(appContext)
                val completed = prefs[KEY_HAS_COMPLETED_SENSITIVITY_WIZARD] ?: syncSnapshot.hasCompletedWizard
                val dismissed = prefs[KEY_SENSITIVITY_WIZARD_DISMISSED] ?: syncSnapshot.isDismissed
                val quietDb = (prefs[KEY_WIZARD_QUIET_FLOOR_DBFS] ?: syncSnapshot.quietFloorDbfs)
                    .let { if (it.isFinite()) it.coerceIn(-96.0f, 0.0f) else -62.0f }
                val noisyDb = (prefs[KEY_WIZARD_NOISY_FLOOR_DBFS] ?: syncSnapshot.noisyFloorDbfs)
                    .let { if (it.isFinite()) it.coerceIn(-96.0f, 0.0f) else -38.0f }
                val bias = (prefs[KEY_WIZARD_SUGGESTED_BIAS_OFFSET] ?: syncSnapshot.suggestedBiasOffset)
                    .let {
                        if (it.isFinite()) {
                            it.coerceIn(WakeSensitivityAiTuner.MIN_BIAS_OFFSET, WakeSensitivityAiTuner.MAX_BIAS_OFFSET)
                        } else {
                            0.0f
                        }
                    }
                val completedAt = prefs[KEY_WIZARD_COMPLETED_AT_MS] ?: syncSnapshot.completedAtEpochMs
                val resolved = SensitivityWizardPersistedState(
                    hasCompletedWizard = completed,
                    isDismissed = dismissed,
                    quietFloorDbfs = quietDb,
                    noisyFloorDbfs = noisyDb,
                    suggestedBiasOffset = bias,
                    completedAtEpochMs = completedAt
                )
                _sensitivityWizardPersistedState.value = resolved
                resolved
            }
        return kotlinx.coroutines.flow.merge(_sensitivityWizardPersistedState, dataStoreFlow)
            .distinctUntilChanged()
    }

    suspend fun dismissSensitivityWizard(context: Context): SensitivityWizardPersistedState {
        val appContext = context.applicationContext ?: context
        val current = refreshSensitivityWizardPersistedStateSync(appContext)
        val next = current.copy(isDismissed = true)
        _sensitivityWizardPersistedState.value = next
        wizardPrefs(appContext).edit().putBoolean("is_dismissed", true).apply()
        runCatching {
            kotlinx.coroutines.withTimeoutOrNull(1000L) {
                resolveDataStore(appContext).edit { preferences ->
                    preferences[KEY_SENSITIVITY_WIZARD_DISMISSED] = true
                }
            }
        }
        return next
    }

    suspend fun saveSensitivityWizardCompletion(
        context: Context,
        quietFloorDbfs: Float,
        noisyFloorDbfs: Float,
        suggestedBiasOffset: Float,
        completedAtEpochMs: Long = System.currentTimeMillis()
    ): SensitivityWizardPersistedState {
        val appContext = context.applicationContext ?: context
        val safeQuiet = if (quietFloorDbfs.isFinite()) quietFloorDbfs.coerceIn(-96.0f, 0.0f) else -62.0f
        val safeNoisy = if (noisyFloorDbfs.isFinite()) noisyFloorDbfs.coerceIn(-96.0f, 0.0f) else -38.0f
        val safeBias = if (suggestedBiasOffset.isFinite()) {
            suggestedBiasOffset.coerceIn(WakeSensitivityAiTuner.MIN_BIAS_OFFSET, WakeSensitivityAiTuner.MAX_BIAS_OFFSET)
        } else {
            0.0f
        }
        val next = SensitivityWizardPersistedState(
            hasCompletedWizard = true,
            isDismissed = false,
            quietFloorDbfs = safeQuiet,
            noisyFloorDbfs = safeNoisy,
            suggestedBiasOffset = safeBias,
            completedAtEpochMs = completedAtEpochMs
        )
        _sensitivityWizardPersistedState.value = next
        wizardPrefs(appContext).edit()
            .putBoolean("has_completed", true)
            .putBoolean("is_dismissed", false)
            .putFloat("quiet_floor_dbfs", safeQuiet)
            .putFloat("noisy_floor_dbfs", safeNoisy)
            .putFloat("suggested_bias_offset", safeBias)
            .putLong("completed_at_ms", completedAtEpochMs)
            .apply()
        runCatching {
            kotlinx.coroutines.withTimeoutOrNull(1000L) {
                resolveDataStore(appContext).edit { preferences ->
                    preferences[KEY_HAS_COMPLETED_SENSITIVITY_WIZARD] = true
                    preferences[KEY_SENSITIVITY_WIZARD_DISMISSED] = false
                    preferences[KEY_WIZARD_QUIET_FLOOR_DBFS] = safeQuiet
                    preferences[KEY_WIZARD_NOISY_FLOOR_DBFS] = safeNoisy
                    preferences[KEY_WIZARD_SUGGESTED_BIAS_OFFSET] = safeBias
                    preferences[KEY_WIZARD_COMPLETED_AT_MS] = completedAtEpochMs
                }
            }
        }
        return next
    }

    suspend fun resetSensitivityWizardForTest(context: Context) {
        val appContext = context.applicationContext ?: context
        _sensitivityWizardPersistedState.value = SensitivityWizardPersistedState()
        wizardPrefs(appContext).edit().clear().apply()
        runCatching {
            kotlinx.coroutines.withTimeoutOrNull(1000L) {
                resolveDataStore(appContext).edit { preferences ->
                    preferences.remove(KEY_HAS_COMPLETED_SENSITIVITY_WIZARD)
                    preferences.remove(KEY_SENSITIVITY_WIZARD_DISMISSED)
                    preferences.remove(KEY_WIZARD_QUIET_FLOOR_DBFS)
                    preferences.remove(KEY_WIZARD_NOISY_FLOOR_DBFS)
                    preferences.remove(KEY_WIZARD_SUGGESTED_BIAS_OFFSET)
                    preferences.remove(KEY_WIZARD_COMPLETED_AT_MS)
                }
            }
        }
    }

    suspend fun resetCalibrationAndSensitivitySettingsToDefaults(context: Context) {
        val appContext = context.applicationContext ?: context
        resetSensitivityWizardForTest(appContext)
        _customWakeWordState.value = DEFAULT_CUSTOM_WAKE_WORD
        _wakeWordSensitivityState.value = DEFAULT_WAKE_WORD_SENSITIVITY
        _wakeSensitivityConfigState.value = WakeSensitivityConfig()
        runCatching {
            kotlinx.coroutines.withTimeoutOrNull(1500L) {
                resolveDataStore(appContext).edit { preferences ->
                    preferences.remove(KEY_CUSTOM_WAKE_WORD_PHRASE)
                    preferences.remove(KEY_VOICE_SENSITIVITY)
                    preferences.remove(KEY_CUSTOM_WAKE_WORD_SENSITIVITY)
                    preferences.remove(KEY_WAKE_WORD_DETECTION_SENSITIVITY)
                    preferences.remove(KEY_SCREEN_OFF_BATTERY_SAVER_ENABLED)
                    preferences.remove(KEY_AI_AUTO_SENSITIVITY_ENABLED)
                    preferences.remove(KEY_MANUAL_SENSITIVITY_THRESHOLD)
                    preferences.remove(KEY_AI_TARGET_SENSITIVITY)
                    preferences.remove(KEY_AI_SENSITIVITY_BIAS_OFFSET)
                    preferences.remove(KEY_LAST_WORKING_CALIBRATED_SENSITIVITY)
                    preferences.remove(KEY_AI_SENSITIVITY_STATUS)
                    preferences.remove(KEY_AI_SENSITIVITY_REASONING)
                    preferences.remove(KEY_AI_SENSITIVITY_CALIBRATED_AT_MS)
                    preferences.remove(KEY_AI_SENSITIVITY_FAILURE_MSG)
                }
            }
        }
    }

    /**
     * Persists a new or updated custom wake word phrase into Jetpack [DataStore] and synchronizes it
     * with [AppSettingsManager] and [WakeWordVoiceService].
     */
    suspend fun saveCustomWakeWord(
        context: Context,
        phrase: String,
        chatId: Long? = null,
        sensitivity: Float = _wakeWordSensitivityState.value,
        chatTitle: String? = null
    ): String {
        val appContext = context.applicationContext ?: context
        val sanitized = phrase.trim().ifBlank { DEFAULT_CUSTOM_WAKE_WORD }
        val coercedSensitivity = sensitivity.coerceIn(0.50f, 0.98f)
        val validChatId = chatId?.takeIf { it > 0L }
        val cleanTitle = chatTitle?.trim()?.takeIf { it.isNotBlank() }
        val now = System.currentTimeMillis()

        runCatching {
            kotlinx.coroutines.withTimeoutOrNull(1500L) {
                resolveDataStore(appContext).edit { preferences ->
                    preferences[KEY_CUSTOM_WAKE_WORD_PHRASE] = sanitized
                    preferences[KEY_VOICE_SENSITIVITY] = coercedSensitivity
                    preferences[KEY_CUSTOM_WAKE_WORD_SENSITIVITY] = coercedSensitivity
                    preferences[KEY_WAKE_WORD_DETECTION_SENSITIVITY] = coercedSensitivity
                    preferences[KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_ID] = validChatId ?: -1L
                    if (cleanTitle != null) {
                        preferences[KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_TITLE] = cleanTitle
                    } else if (validChatId == null) {
                        preferences.remove(KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_TITLE)
                    }
                    preferences[KEY_CUSTOM_WAKE_WORD_UPDATED_AT_MS] = now
                }
            }
        }

        _customWakeWordState.value = sanitized
        _wakeWordSensitivityState.value = coercedSensitivity
        _selectedWakeTargetChatIdState.value = validChatId
        if (cleanTitle != null || validChatId == null) {
            _selectedWakeTargetChatTitleState.value = cleanTitle
        }
        _customWakeWordConfigState.value = CustomWakeWordDataStoreConfig(
            phrase = sanitized,
            sensitivity = coercedSensitivity,
            targetChatId = validChatId,
            targetChatTitle = cleanTitle ?: if (validChatId != null) _selectedWakeTargetChatTitleState.value else null,
            screenOffBatterySaverEnabled = _screenOffBatterySaverState.value,
            updatedAtEpochMs = now
        )

        // Keep SharedPreferences and WakeWordVoiceService in sync for immediate background/foreground recognition
        AppSettingsManager.saveCustomWakeWordPhrase(
            context = appContext,
            phrase = sanitized,
            chatId = validChatId,
            sensitivity = coercedSensitivity,
            chatTitle = cleanTitle
        )
        return sanitized
    }

    /**
     * Observes the Screen-Off Battery Saver setting (`true` = reduce wake word detection polling
     * frequency when the screen is off) from Jetpack [DataStore].
     */
    fun observeScreenOffBatterySaver(context: Context): Flow<Boolean> {
        val appContext = context.applicationContext ?: context
        return resolveDataStore(appContext).data
            .catch { _ ->
                emit(emptyPreferences())
            }
            .map { preferences ->
                val enabled = preferences[KEY_SCREEN_OFF_BATTERY_SAVER_ENABLED]
                    ?: AppSettingsManager.isScreenOffBatterySaverEnabled(appContext)
                _screenOffBatterySaverState.value = enabled
                enabled
            }
            .distinctUntilChanged()
    }

    /**
     * Persists the Screen-Off Battery Saver toggle in Jetpack [DataStore] and synchronizes it
     * with [AppSettingsManager] and [WakeWordVoiceService].
     */
    suspend fun saveScreenOffBatterySaver(context: Context, enabled: Boolean): Boolean {
        val appContext = context.applicationContext ?: context
        val now = System.currentTimeMillis()
        runCatching {
            kotlinx.coroutines.withTimeoutOrNull(1500L) {
                resolveDataStore(appContext).edit { preferences ->
                    preferences[KEY_SCREEN_OFF_BATTERY_SAVER_ENABLED] = enabled
                    preferences[KEY_CUSTOM_WAKE_WORD_UPDATED_AT_MS] = now
                }
            }
        }
        _screenOffBatterySaverState.value = enabled
        _customWakeWordConfigState.value = _customWakeWordConfigState.value.copy(
            screenOffBatterySaverEnabled = enabled,
            updatedAtEpochMs = now
        )
        AppSettingsManager.setScreenOffBatterySaverEnabled(appContext, enabled)
        return enabled
    }

    suspend fun getScreenOffBatterySaver(context: Context): Boolean {
        return kotlinx.coroutines.withTimeoutOrNull(1500L) {
            observeScreenOffBatterySaver(context).first()
        } ?: _screenOffBatterySaverState.value
    }

    /**
     * Reads the current custom wake word phrase from Jetpack [DataStore].
     */
    suspend fun getCustomWakeWord(context: Context): String {
        return kotlinx.coroutines.withTimeoutOrNull(1500L) {
            observeCustomWakeWord(context).first()
        } ?: _customWakeWordState.value
    }

    /**
     * Reads the full [CustomWakeWordDataStoreConfig] (phrase, sensitivity, associated chatId/title)
     * from Jetpack [DataStore].
     */
    suspend fun getCustomWakeWordConfig(context: Context): CustomWakeWordDataStoreConfig {
        return kotlinx.coroutines.withTimeoutOrNull(1500L) {
            observeCustomWakeWordConfig(context).first()
        } ?: _customWakeWordConfigState.value
    }

    /**
     * Reads the associated conversation ID (`targetChatId`) from Jetpack [DataStore].
     */
    suspend fun getSelectedWakeTargetChatId(context: Context): Long? {
        return getCustomWakeWordConfig(context).targetChatId
    }

    /**
     * Persists the selected Firestore Gemini chat session as the active wake-word target in Jetpack [DataStore]
     * and synchronizes it with [AppSettingsManager] and [WakeWordVoiceService].
     */
    suspend fun saveSelectedWakeTargetChat(
        context: Context,
        localChatId: Long,
        remoteDocId: String,
        chatTitle: String,
        wakePhrase: String? = null,
        sensitivity: Float = _wakeWordSensitivityState.value
    ): Long {
        val appContext = context.applicationContext ?: context
        val resolvedPhrase = wakePhrase?.trim()?.takeIf { it.isNotBlank() }
            ?: _customWakeWordState.value.ifBlank { DEFAULT_CUSTOM_WAKE_WORD }
        val coercedSensitivity = sensitivity.coerceIn(0.50f, 0.98f)
        val cleanTitle = chatTitle.trim().takeIf { it.isNotBlank() }
        val now = System.currentTimeMillis()

        runCatching {
            kotlinx.coroutines.withTimeoutOrNull(1500L) {
                resolveDataStore(appContext).edit { preferences ->
                    preferences[KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_ID] = localChatId
                    if (cleanTitle != null) {
                        preferences[KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_TITLE] = cleanTitle
                    }
                    preferences[KEY_SELECTED_FIRESTORE_WAKE_CHAT_DOC_ID] = remoteDocId
                    preferences[KEY_SELECTED_FIRESTORE_WAKE_CHAT_TITLE] = chatTitle
                    preferences[KEY_CUSTOM_WAKE_WORD_PHRASE] = resolvedPhrase
                    preferences[KEY_VOICE_SENSITIVITY] = coercedSensitivity
                    preferences[KEY_CUSTOM_WAKE_WORD_SENSITIVITY] = coercedSensitivity
                    preferences[KEY_WAKE_WORD_DETECTION_SENSITIVITY] = coercedSensitivity
                    preferences[KEY_CUSTOM_WAKE_WORD_UPDATED_AT_MS] = now
                }
            }
        }

        _selectedWakeTargetChatIdState.value = localChatId.takeIf { it > 0L }
        _selectedWakeTargetChatTitleState.value = cleanTitle
        _selectedWakeTargetDocIdState.value = remoteDocId.takeIf { it.isNotBlank() }
        _customWakeWordState.value = resolvedPhrase
        _wakeWordSensitivityState.value = coercedSensitivity
        _customWakeWordConfigState.value = CustomWakeWordDataStoreConfig(
            phrase = resolvedPhrase,
            sensitivity = coercedSensitivity,
            targetChatId = localChatId.takeIf { it > 0L },
            targetChatTitle = cleanTitle,
            screenOffBatterySaverEnabled = _screenOffBatterySaverState.value,
            updatedAtEpochMs = now
        )

        AppSettingsManager.saveCustomWakeWordPhrase(
            context = appContext,
            phrase = resolvedPhrase,
            chatId = localChatId.takeIf { it > 0L },
            sensitivity = coercedSensitivity,
            chatTitle = cleanTitle
        )
        com.example.voice.LocalKeywordSpotterEngine.syncConfiguration(
            customWakePhrase = resolvedPhrase,
            sensitivityThreshold = coercedSensitivity,
            targetChatId = localChatId.takeIf { it > 0L },
            targetChatTitle = chatTitle
        )
        return localChatId
    }

    /**
     * Resets the custom wake word in Jetpack [DataStore] back to [DEFAULT_CUSTOM_WAKE_WORD] ("Hey Gemini").
     */
    suspend fun resetCustomWakeWord(context: Context): String {
        val result = saveCustomWakeWord(
            context = context,
            phrase = DEFAULT_CUSTOM_WAKE_WORD,
            chatId = null,
            sensitivity = DEFAULT_WAKE_WORD_SENSITIVITY,
            chatTitle = null
        )
        AppSettingsManager.resetCustomWakeWordPhrase(context)
        return result
    }

    /**
     * Per-phrase metadata persisted atomically when the 3-Take Wake-Word Trainer finishes.
     * Stored in SharedPreferences + reactive StateFlow so Room Database stays strictly untouched at v29.
     */
    data class TrainedWakeWordCalibrationMeta(
        val phrase: String,
        val normalizedPhrase: String,
        val recommendedSensitivity: Float,
        val ambientFloorDb: Float,
        val ambientNoiseOffsetDb: Float,
        val environmentPresetName: String,
        val bestClipIndex: Int,
        val overallConfidence: Float,
        val averageSnrDb: Float,
        val trainedAtEpochMs: Long
    )

    private const val PREF_TRAINED_WAKE_META_PREFIX = "trained_wake_meta_v1_"
    private val _trainedWakeCalibrationMetaMap = MutableStateFlow<Map<String, TrainedWakeWordCalibrationMeta>>(emptyMap())
    val trainedWakeCalibrationMetaMap: StateFlow<Map<String, TrainedWakeWordCalibrationMeta>> =
        _trainedWakeCalibrationMetaMap.asStateFlow()

    private fun trainerMetaKey(normalizedPhrase: String): String {
        val safe = normalizedPhrase.trim().lowercase(java.util.Locale.US).replace(Regex("[^a-z0-9]+"), "_")
        return "$PREF_TRAINED_WAKE_META_PREFIX$safe"
    }

    fun saveTrainedWakeWordCalibrationMeta(
        context: Context,
        meta: TrainedWakeWordCalibrationMeta
    ) {
        val appContext = context.applicationContext ?: context
        val norm = com.example.voice.WakePhraseValidationEngine.normalizePhrase(meta.phrase)
        if (norm.isBlank()) return
        val normalizedMeta = meta.copy(normalizedPhrase = norm)
        val encoded = listOf(
            normalizedMeta.phrase.replace("|", " "),
            normalizedMeta.normalizedPhrase,
            normalizedMeta.recommendedSensitivity.toString(),
            normalizedMeta.ambientFloorDb.toString(),
            normalizedMeta.ambientNoiseOffsetDb.toString(),
            normalizedMeta.environmentPresetName,
            normalizedMeta.bestClipIndex.toString(),
            normalizedMeta.overallConfidence.toString(),
            normalizedMeta.averageSnrDb.toString(),
            normalizedMeta.trainedAtEpochMs.toString()
        ).joinToString("|")
        runCatching {
            appContext.getSharedPreferences(AppSettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(trainerMetaKey(norm), encoded)
                .apply()
        }
        _trainedWakeCalibrationMetaMap.value = _trainedWakeCalibrationMetaMap.value + (norm to normalizedMeta)
    }

    fun getTrainedWakeWordCalibrationMeta(
        context: Context,
        phrase: String
    ): TrainedWakeWordCalibrationMeta? {
        val norm = com.example.voice.WakePhraseValidationEngine.normalizePhrase(phrase)
        if (norm.isBlank()) return null
        _trainedWakeCalibrationMetaMap.value[norm]?.let { return it }
        val appContext = context.applicationContext ?: context
        val raw = runCatching {
            appContext.getSharedPreferences(AppSettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
                .getString(trainerMetaKey(norm), null)
        }.getOrNull() ?: return null
        val parts = raw.split("|")
        if (parts.size < 10) return null
        val parsed = runCatching {
            TrainedWakeWordCalibrationMeta(
                phrase = parts[0],
                normalizedPhrase = parts[1],
                recommendedSensitivity = parts[2].toFloat().coerceIn(0.50f, 0.98f),
                ambientFloorDb = parts[3].toFloat(),
                ambientNoiseOffsetDb = parts[4].toFloat().coerceIn(0f, 24f),
                environmentPresetName = parts[5],
                bestClipIndex = parts[6].toInt().coerceIn(0, 2),
                overallConfidence = parts[7].toFloat().coerceIn(0f, 1f),
                averageSnrDb = parts[8].toFloat().coerceAtLeast(0f),
                trainedAtEpochMs = parts[9].toLong()
            )
        }.getOrNull() ?: return null
        _trainedWakeCalibrationMetaMap.value = _trainedWakeCalibrationMetaMap.value + (norm to parsed)
        return parsed
    }

    fun clearTrainedWakeWordCalibrationMetaForTest() {
        _trainedWakeCalibrationMetaMap.value = emptyMap()
    }
}



