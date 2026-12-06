package com.example.util

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.bridge.LocalSyncRelayServer
import com.example.cache.ChatMemoryBufferManager
import com.example.coupler.ChromeBridgeSocketManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

private const val TAG = "AppSettingsManager"

val Context.studioSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = AppSettingsManager.STUDIO_SETTINGS_DATASTORE_NAME
)

/**
 * Result summary of a [AppSettingsManager.forceResetAndClear] system hygiene execution.
 */
data class HygieneResetResult(
    val relayServerStopped: Boolean,
    val bridgeSocketPortReset: Int,
    val audioBufferCleared: Boolean,
    val memoryBufferDetached: Boolean,
    val flushedCacheFilesCount: Int,
    val roomTablesPreserved: Boolean = true,
    val timestampMs: Long = System.currentTimeMillis()
) {
    val summaryMessage: String
        get() = "System hygiene complete: relay socket stopped, audio & memory buffers cleared, $flushedCacheFilesCount cache file(s) flushed (Room tables preserved)."
}

/**
 * Central manager for application-wide settings, system hygiene (`forceResetAndClear`),
 * favorite chat sessions, contextual wake-word routing preferences, and 30-day backup
 * export timestamp tracking.
 */
object AppSettingsManager {

    const val PREFS_NAME = "gemini_wake_settings"
    const val KEY_LAST_BACKUP_EXPORT_MS = "last_backup_export_epoch_ms"
    const val KEY_LAST_BACKUP_REMINDER_SHOWN_MS = "last_backup_reminder_shown_ms"
    const val KEY_FAVORITE_CHAT_IDS = "favorite_chat_ids_csv"
    const val KEY_PINNED_CHAT_IDS = "pinned_chat_ids_csv"
    const val KEY_PINNED_TIMESTAMPS_MAP = "pinned_chat_timestamps_map_entries"
    const val KEY_CONTEXTUAL_ROUTING_ENABLED = "contextual_wake_routing_enabled"
    const val KEY_PROMPT_FAVORITES_ON_GENERAL_WAKE = "prompt_favorites_on_general_wake"
    const val KEY_FIRST_INSTALL_TIMESTAMP_MS = "first_install_timestamp_ms"
    const val KEY_CHAT_CATEGORY_MAP = "chat_category_map_entries"
    const val KEY_MESSAGE_CATEGORY_MAP = "message_category_map_entries"
    const val KEY_CHAT_TAGS_MAP = "chat_tags_map_entries"
    const val KEY_CUSTOM_CATEGORIES_CSV = "custom_chat_categories_csv"
    const val KEY_LOW_POWER_MODE_ENABLED = "low_power_mode_enabled"
    const val KEY_SCREEN_OFF_BATTERY_SAVER_ENABLED = "screen_off_battery_saver_enabled"
    const val KEY_OFFLINE_QUEST_QUEUEING_ENABLED = "offline_quest_queueing_enabled"
    const val KEY_CUSTOM_WAKE_WORD_PHRASE = "custom_wake_word_phrase"
    const val KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_ID = "custom_wake_word_target_chat_id_v68"
    const val KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_TITLE = "custom_wake_word_target_chat_title_v68"
    const val KEY_CUSTOM_WAKE_WORD_SENSITIVITY = "wake_word_sensitivity"
    const val KEY_CHAT_PRIORITY_MAP = "chat_priority_map_entries"
    const val KEY_ACTIVE_LOCATION_PROFILE = "active_location_profile_name"
    const val KEY_QUIET_MODE_ENABLED = "quiet_mode_enabled"
    const val KEY_CONTEXT_TRIGGER_RULES = "context_trigger_rules_entries"
    const val KEY_CHAT_IMPORTANCE_ORDER_MAP = "chat_importance_order_map_entries"
    const val KEY_CHAT_AVATAR_MAP = "chat_avatar_map_entries"
    const val KEY_CHAT_INITIAL_PROMPT_MAP = "chat_initial_prompt_map_entries"
    const val KEY_WAKE_WORD_ACTION_MAP = "wake_word_action_map_entries"
    const val KEY_CATEGORY_WAKE_WORD_MAP = "category_wake_word_map_entries"
    const val KEY_ADVENTURE_STEALTH_MODE = "adventure_stealth_mode_enabled"
    const val KEY_PINNED_FRIEND_UIDS = "adventure_pinned_friend_uids_csv"
    const val KEY_LOCAL_ADVENTURER_UID = "adventure_local_adventurer_uid"
    const val KEY_GEMINI_MODEL_TIER = "gemini_model_tier"
    const val KEY_GEMINI_PROCESSING_MODE = "gemini_processing_mode"
    const val KEY_USE_GOOGLE_SEARCH = "use_google_search"
    const val KEY_USE_GOOGLE_MAPS = "use_google_maps"
    const val KEY_ASSISTANT_VOICE_ENABLED = "assistant_voice_enabled"
    const val KEY_ASSISTANT_VOICE_VOLUME = "assistant_voice_volume"
    const val KEY_USER_TURN_BUFFER_LIMIT = "user_turn_buffer_limit"
    const val KEY_MAX_BUFFER_TURNS = "max_buffer_turns"
    const val KEY_PINNED_MESSAGE_IDS = "pinned_message_ids_csv"
    const val MIN_CONFIGURABLE_BUFFER_TURNS = 15
    const val MAX_CONFIGURABLE_BUFFER_TURNS = 100
    const val DEFAULT_MAX_BUFFER_TURNS = 100
    val PRESET_BUFFER_TURN_LIMITS = listOf(15, 50, 80, 100)
    const val KEY_REQUIRE_STARTUP_LOCK = "require_startup_lock"
    const val KEY_REQUIRE_VAULT_LOCK = "require_vault_lock"
    const val KEY_NEXUS_OVERLAY_MODE = "nexus_overlay_mode"
    const val KEY_NEXUS_WINDOW_NORM_X = "nexus_window_norm_x"
    const val KEY_NEXUS_WINDOW_NORM_Y = "nexus_window_norm_y"
    const val KEY_NEXUS_TAB_VISIBLE = "nexus_tab_visible"
    const val KEY_NEXUS_QUICK_BAR_VISIBLE = "nexus_quick_bar_visible"
    const val KEY_NEXUS_QUICK_BAR_COLLAPSED = "nexus_quick_bar_collapsed"
    const val KEY_CHAT_TEXT_SIZE_MODE = "chat_text_size_mode"
    const val KEY_CHAT_LAST_READ_MAP = "chat_last_read_timestamps_map"
    const val KEY_SYNC_THREAD_LAST_READ_MAP = "sync_thread_last_read_timestamps_map"
    const val KEY_CHAT_PROFILE_TAB_VISIBLE = "chat_profile_tab_visible"
    const val KEY_CHAT_PROFILE_TAB_PINNED = "chat_profile_tab_pinned"
    const val KEY_CHAT_PROFILE_AUTO_HIDE_ENABLED = "chat_profile_auto_hide_enabled"
    const val KEY_NOTIFICATION_DELIVERY_MODE = "notification_delivery_mode"
    const val KEY_KEYWORD_DICTIONARY_RULES = "keyword_dictionary_rules_json_v1"
    const val KEY_KEYWORD_DICTIONARY_TOMBSTONES = "keyword_dictionary_tombstones_v1"
    const val KEY_ADAPTIVE_SAMPLING_MODE = "adaptive_sampling_mode_v1"
    const val KEY_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD = "adaptive_background_sensitivity_threshold_v1"
    const val MIN_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD = 0.25f
    const val MAX_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD = 0.95f
    const val DEFAULT_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD = 0.60f
    const val KEY_SMART_BATTERY_SAVER_ENABLED = "smart_battery_saver_enabled_v1"
    const val DEFAULT_SMART_BATTERY_SAVER_ENABLED = false
    const val SMART_BATTERY_SAVER_THRESHOLD_PCT = 20
    const val KEY_AGGRESSIVE_BACKGROUND_SAMPLING_ENABLED = "aggressive_background_sampling_enabled_v1"
    const val DEFAULT_AGGRESSIVE_BACKGROUND_SAMPLING_ENABLED = false
    const val KEY_ADAPTIVE_BACKGROUND_SAMPLING_PAUSED = "adaptive_background_sampling_paused_v1"
    const val DEFAULT_ADAPTIVE_BACKGROUND_SAMPLING_PAUSED = false
    const val KEY_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT = "six_hour_battery_alert_threshold_pct_v1"
    const val MIN_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT = 1.0f
    const val MAX_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT = 25.0f
    const val DEFAULT_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT = 6.0f
    const val KEY_DAILY_BATTERY_DRAIN_THRESHOLD_PCT = "daily_battery_drain_threshold_pct_v1"
    const val MIN_DAILY_BATTERY_DRAIN_THRESHOLD_PCT = 2.0f
    const val MAX_DAILY_BATTERY_DRAIN_THRESHOLD_PCT = 50.0f
    const val DEFAULT_DAILY_BATTERY_DRAIN_THRESHOLD_PCT = 12.0f
    const val KEY_SOFT_POWER_THRESHOLD_NOTIFICATION_ENABLED = "soft_power_threshold_notification_enabled_v1"
    const val DEFAULT_SOFT_POWER_THRESHOLD_NOTIFICATION_ENABLED = true
    const val KEY_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT = "soft_power_notification_threshold_pct_v1"
    const val MIN_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT = 1.0f
    const val MAX_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT = 30.0f
    const val DEFAULT_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT = 8.0f
    const val KEY_LISTENING_WAVEFORM_THEME = "listening_waveform_theme_v1"
    const val KEY_POST_WAKE_LISTENING_TIMEOUT_SEC = "post_wake_listening_timeout_sec_v68"
    const val MIN_POST_WAKE_LISTENING_TIMEOUT_SEC = 5
    const val MAX_POST_WAKE_LISTENING_TIMEOUT_SEC = 60
    const val DEFAULT_POST_WAKE_LISTENING_TIMEOUT_SEC = 15
    const val KEY_PROXIMITY_GESTURE_MUTE_ENABLED = "proximity_gesture_mute_enabled_v68"
    const val DEFAULT_PROXIMITY_GESTURE_MUTE_ENABLED = false
    const val STUDIO_SETTINGS_DATASTORE_NAME = "gemi_studio_settings"
    const val KEY_LOCAL_STUDIO_STORAGE_LIMIT_MB = "local_studio_storage_limit_mb"
    const val DEFAULT_LOCAL_STUDIO_STORAGE_LIMIT_MB = 1536L
    const val KEY_STUDIO_DRIVE_UPLOAD_WIFI_ONLY = "studio_drive_upload_wifi_only"
    const val DEFAULT_STUDIO_DRIVE_UPLOAD_WIFI_ONLY = true
    const val KEY_STUDIO_LIFECYCLE_LOGGING_ENABLED = "studio_lifecycle_logging_enabled"
    const val DEFAULT_STUDIO_LIFECYCLE_LOGGING_ENABLED = true
    const val KEY_CRASHLYTICS_COLLECTION_ENABLED = "crashlytics_collection_enabled"
    const val DEFAULT_CRASHLYTICS_COLLECTION_ENABLED = true
    const val KEY_CRASHLYTICS_VERBOSE_VOICE_LOGS_ENABLED = "crashlytics_verbose_voice_logs_enabled"
    const val DEFAULT_CRASHLYTICS_VERBOSE_VOICE_LOGS_ENABLED = true
    const val DEFAULT_NEXUS_OVERLAY_MODE = "MINIMIZED_PILL"
    const val DEFAULT_NEXUS_TAB_VISIBLE = true
    const val DEFAULT_NEXUS_QUICK_BAR_VISIBLE = true
    const val DEFAULT_NEXUS_QUICK_BAR_COLLAPSED = false
    const val DEFAULT_CHAT_PROFILE_TAB_VISIBLE = true
    const val DEFAULT_CHAT_PROFILE_TAB_PINNED = false
    const val DEFAULT_CHAT_PROFILE_AUTO_HIDE_ENABLED = true
    const val DEFAULT_USER_TURN_BUFFER_LIMIT = 100
    const val DEFAULT_CUSTOM_WAKE_WORD_PHRASE = "Hey Gemini"
    const val DEFAULT_CUSTOM_WAKE_WORD_SENSITIVITY = 0.78f
    const val KEY_WAKE_WORD_SENSITIVITY_THRESHOLD = "wake_word_sensitivity_threshold_v34"
    const val MIN_WAKE_WORD_SENSITIVITY_THRESHOLD = 0.40f
    const val MAX_WAKE_WORD_SENSITIVITY_THRESHOLD = 0.95f
    const val DEFAULT_WAKE_WORD_SENSITIVITY_THRESHOLD = 0.60f
    const val KEY_WAKE_WORD_ENVIRONMENT_PRESET = "wake_word_environment_preset_v34"
    const val KEY_AMBIENT_NOISE_FLOOR_OFFSET_DB = "ambient_noise_floor_offset_db_v55"
    const val MIN_AMBIENT_NOISE_FLOOR_OFFSET_DB = 0f
    const val MAX_AMBIENT_NOISE_FLOOR_OFFSET_DB = 24f
    const val DEFAULT_AMBIENT_NOISE_FLOOR_OFFSET_DB = 0f
    const val KEY_MANUAL_VAD_OFFSET_ENABLED = "manual_vad_offset_enabled_v55"
    const val DEFAULT_MANUAL_VAD_OFFSET_ENABLED = false
    const val KEY_MANUAL_VAD_OFFSET_TARGET_DB = "manual_vad_offset_target_db_v55"
    const val DEFAULT_MANUAL_VAD_OFFSET_TARGET_DB = 6f
    const val KEY_CUSTOM_WAKE_ALIASES = "custom_wake_aliases_csv_v34"
    const val KEY_DICTATION_SILENCE_THRESHOLD_SEC = "dictation_silence_threshold_sec_v41"
    const val MIN_DICTATION_SILENCE_THRESHOLD_SEC = 0
    const val MAX_DICTATION_SILENCE_THRESHOLD_SEC = 15
    const val DEFAULT_DICTATION_SILENCE_THRESHOLD_SEC = 5
    val PRESET_DICTATION_SILENCE_THRESHOLDS_SEC = listOf(0, 3, 5, 8, 10, 15)
    const val KEY_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION = "auto_send_after_manual_mic_dictation"
    const val DEFAULT_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION = false
    const val KEY_CUSTOM_DICTATION_PATTERN_ADAPTATION_ENABLED = "custom_dictation_pattern_adaptation_enabled"
    const val DEFAULT_CUSTOM_DICTATION_PATTERN_ADAPTATION_ENABLED = true
    const val KEY_CHAT_RESPONSE_DAZZLER_ENABLED = "chat_response_dazzler_enabled"
    const val DEFAULT_CHAT_RESPONSE_DAZZLER_ENABLED = true
    const val KEY_CHAT_RESPONSE_DAZZLER_INTENSITY = "chat_response_dazzler_intensity"
    const val KEY_CHAT_RESPONSE_DAZZLER_HAPTIC_ENABLED = "chat_response_dazzler_haptic_enabled"
    const val DEFAULT_CHAT_RESPONSE_DAZZLER_HAPTIC_ENABLED = true
    const val KEY_VOICE_RESPONSE_DELAY_MS = "voice_response_delay_ms_v46"
    const val MIN_VOICE_RESPONSE_DELAY_MS = 0L
    const val MAX_VOICE_RESPONSE_DELAY_MS = 1000L
    const val DEFAULT_VOICE_RESPONSE_DELAY_MS = 180L
    val PRESET_VOICE_RESPONSE_DELAYS_MS = listOf(0L, 180L, 400L, 800L)
    const val KEY_SILENT_DEBUG_OVERLAY_ENABLED = "silent_debug_overlay_enabled_v46"
    const val DEFAULT_SILENT_DEBUG_OVERLAY_ENABLED = false
    const val KEY_SILENT_DEBUG_HUD_NORM_X = "silent_debug_hud_norm_x_v46"
    const val KEY_SILENT_DEBUG_HUD_NORM_Y = "silent_debug_hud_norm_y_v46"
    const val DEFAULT_SILENT_DEBUG_HUD_NORM_X = 0.03f
    const val DEFAULT_SILENT_DEBUG_HUD_NORM_Y = 0.08f
    const val KEY_WAKE_WORD_STARTER_PROMPT_MAP = "wake_word_starter_prompt_map_v46"
    const val KEY_WAKE_WORD_NEW_CHAT_TITLE_MAP = "wake_word_new_chat_title_map_v46"
    const val KEY_APP_COLOR_PALETTE = "app_color_palette_v50"
    const val KEY_APP_THEME_MODE = "app_theme_mode_v50"
    const val KEY_HAS_REQUESTED_RECORD_AUDIO_BEFORE = "has_requested_record_audio_before_v50"
    const val KEY_HANDS_FREE_PILL_NORM_X = "hands_free_pill_norm_x_v52"
    const val KEY_HANDS_FREE_PILL_NORM_Y = "hands_free_pill_norm_y_v52"
    const val DEFAULT_HANDS_FREE_PILL_NORM_X = 0.50f
    const val DEFAULT_HANDS_FREE_PILL_NORM_Y = 0.25f
    const val KEY_SYNC_STATUS_PILL_NORM_X = "sync_status_pill_norm_x_v56"
    const val KEY_SYNC_STATUS_PILL_NORM_Y = "sync_status_pill_norm_y_v56"
    const val DEFAULT_SYNC_STATUS_PILL_NORM_X = 0.50f
    const val DEFAULT_SYNC_STATUS_PILL_NORM_Y = 0.06f
    const val KEY_WS_BRIDGE_PILL_NORM_X = "ws_bridge_pill_norm_x_v56"
    const val KEY_WS_BRIDGE_PILL_NORM_Y = "ws_bridge_pill_norm_y_v56"
    const val DEFAULT_WS_BRIDGE_PILL_NORM_X = 0.14f
    const val DEFAULT_WS_BRIDGE_PILL_NORM_Y = 0.90f
    const val KEY_PREFER_BUILT_IN_MIC = "prefer_built_in_mic_v52"
    const val DEFAULT_PREFER_BUILT_IN_MIC = true
    const val KEY_SELECTED_TTS_ENGINE = "selected_tts_engine_v52"
    const val DEFAULT_SELECTED_TTS_ENGINE = "com.google.android.tts"
    const val KEY_SELECTED_TTS_VOICE_NAME = "selected_tts_voice_name_v52"
    const val DEFAULT_SELECTED_TTS_VOICE_NAME = ""
    const val KEY_WAKE_WORD_DETECTED_HAPTIC_ENABLED = "wake_word_detected_haptic_enabled_v53"
    const val DEFAULT_WAKE_WORD_DETECTED_HAPTIC_ENABLED = true
    const val KEY_SYSTEM_ERROR_HAPTIC_ENABLED = "haptic_mgr_system_error_enabled_v68"
    const val DEFAULT_SYSTEM_ERROR_HAPTIC_ENABLED = true
    const val KEY_HAS_COMPLETED_FIRST_WAKE_ONBOARDING = "has_completed_first_wake_onboarding_v68"
    const val KEY_ZIP_IMPORT_CLOUD_UPLOAD_ENABLED = "zip_import_cloud_upload_enabled_v68"
    const val KEY_TTS_ENGINE_SWITCH_HAPTIC_ENABLED = "tts_engine_switch_haptic_enabled_v53"
    const val DEFAULT_TTS_ENGINE_SWITCH_HAPTIC_ENABLED = true
    const val KEY_SELECTED_ORION_VOICE_PERSONA = "selected_orion_voice_persona_v53"
    const val DEFAULT_SELECTED_ORION_VOICE_PERSONA = "Fenrir"
    const val KEY_TTS_SENTIMENT_HAPTIC_ENABLED = "tts_sentiment_haptic_enabled_v54"
    const val DEFAULT_TTS_SENTIMENT_HAPTIC_ENABLED = true
    const val KEY_TTS_SENTIMENT_HAPTIC_SCALE = "tts_sentiment_haptic_scale_v54"
    const val DEFAULT_TTS_SENTIMENT_HAPTIC_SCALE = 1.0f
    const val KEY_TTS_SPEECH_RATE = "tts_speech_rate_v55"
    const val DEFAULT_TTS_SPEECH_RATE = 1.02f
    const val MIN_TTS_SPEECH_RATE = 0.50f
    const val MAX_TTS_SPEECH_RATE = 2.00f
    const val KEY_TTS_SPEECH_PITCH = "tts_speech_pitch_v55"
    const val DEFAULT_TTS_SPEECH_PITCH = 1.00f
    const val MIN_TTS_SPEECH_PITCH = 0.50f
    const val MAX_TTS_SPEECH_PITCH = 2.00f
    const val KEY_DOWNLOADED_TTS_VOICE_PACKS = "downloaded_tts_voice_packs_v55"
    const val KEY_OFFLINE_VOICE_SYNTHESIS_MODE = "offline_voice_synthesis_mode_v55"
    const val DEFAULT_OFFLINE_VOICE_SYNTHESIS_MODE = false
    const val KEY_BACKUP_RETENTION_DAYS = "backup_retention_days_v56"
    const val DEFAULT_BACKUP_RETENTION_DAYS = 30
    const val KEY_ASSISTANT_SPEAKING_HAPTIC_ENABLED = "assistant_speaking_haptic_enabled_v68"
    const val DEFAULT_ASSISTANT_SPEAKING_HAPTIC_ENABLED = true
    const val KEY_HAS_COMPLETED_VOICE_GESTURE_TUTORIAL = "has_completed_voice_gesture_tutorial_v68"
    const val DEFAULT_HAS_COMPLETED_VOICE_GESTURE_TUTORIAL = false
    const val KEY_BACKGROUND_SYNC_THROTTLE_ENABLED = "background_sync_throttle_enabled_v68"
    const val DEFAULT_BACKGROUND_SYNC_THROTTLE_ENABLED = true
    const val KEY_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT = "background_sync_battery_threshold_pct_v68"
    const val MIN_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT = 10
    const val MAX_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT = 50
    const val DEFAULT_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT = 20
    const val KEY_MANUAL_LOW_BATTERY_SYNC_OVERRIDE = "manual_low_battery_sync_override_v69"
    const val DEFAULT_MANUAL_LOW_BATTERY_SYNC_OVERRIDE = false
    const val KEY_DOWNLOADED_OFFLINE_STT_PACKS = "downloaded_offline_stt_packs_v69"
    const val KEY_DOWNLOADED_OFFLINE_TTS_LANG_PACKS = "downloaded_offline_tts_lang_packs_v69"
    const val KEY_GEMINI_NANO_VOICE_LANGUAGE_TAG = "gemini_nano_voice_language_tag_v69"
    const val DEFAULT_GEMINI_NANO_VOICE_LANGUAGE_TAG = "en-US"
    const val KEY_ADAPTIVE_SYNC_ENABLED = "adaptive_sync_enabled_v70"
    const val DEFAULT_ADAPTIVE_SYNC_ENABLED = true
    const val KEY_ADAPTIVE_SYNC_AUTO_RESET_ERROR = "adaptive_sync_auto_reset_error_v70"
    const val DEFAULT_ADAPTIVE_SYNC_AUTO_RESET_ERROR = true
    const val KEY_AUTO_RESET_OVERRIDE_ON_LOW_BATTERY = "auto_reset_override_on_low_battery_v70"
    const val DEFAULT_AUTO_RESET_OVERRIDE_ON_LOW_BATTERY = true
    const val KEY_TTS_VOLUME_BOOST_ENABLED = "tts_volume_boost_3db_enabled_v70"
    const val DEFAULT_TTS_VOLUME_BOOST_ENABLED = false
    const val TTS_VOLUME_BOOST_MILLIBELS = 300 // +3.0 dB amplification
    const val KEY_BACKGROUND_CHARGING_FLUSH_ENABLED = "background_charging_flush_enabled_v70"
    const val DEFAULT_BACKGROUND_CHARGING_FLUSH_ENABLED = true
    const val KEY_BACKGROUND_CHARGING_FLUSH_WIFI_ONLY = "background_charging_flush_wifi_only_v70"
    const val DEFAULT_BACKGROUND_CHARGING_FLUSH_WIFI_ONLY = false
    const val KEY_ADAPTIVE_SYNC_RESET_PILL_ENABLED = "adaptive_sync_reset_pill_enabled_v78"
    const val DEFAULT_ADAPTIVE_SYNC_RESET_PILL_ENABLED = true
    const val KEY_ADAPTIVE_SYNC_RESET_PILL_NORM_X = "adaptive_sync_reset_pill_norm_x_v78"
    const val KEY_ADAPTIVE_SYNC_RESET_PILL_NORM_Y = "adaptive_sync_reset_pill_norm_y_v78"
    const val DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X = 0.88f
    const val DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y = 0.16f

    const val DEFAULT_BATTERY_CAPACITY_MAH = 4300f
    const val BASE_IDLE_APP_DRAIN_MA = 145f
    const val WAKE_WORD_LISTENER_OVERHEAD_MA = 68f

    val PRIMARY_SIDE_FILTER_CATEGORIES = listOf("Work", "Personal", "Learning", "Projects")
    val DEFAULT_CHAT_CATEGORIES = listOf("Work", "Personal", "Learning", "Family", "Projects", "Research")
    val DEFAULT_SUGGESTED_TAGS = listOf("urgent", "daily", "ideas", "code", "notes", "voice")
    val BUILT_IN_PROFILE_AVATARS = listOf("Sparkles", "Briefcase", "GraduationCap", "Heart", "Rocket", "Code", "Shield", "Globe")

    const val BACKUP_REMINDER_THRESHOLD_DAYS = 30L
    const val BACKUP_REMINDER_THRESHOLD_MS = BACKUP_REMINDER_THRESHOLD_DAYS * 24L * 60L * 60L * 1000L

    private val _favoriteChatIds = MutableStateFlow<Set<Long>>(emptySet())
    val favoriteChatIds: StateFlow<Set<Long>> = _favoriteChatIds.asStateFlow()

    private val _pinnedChatIds = MutableStateFlow<Set<Long>>(emptySet())
    val pinnedChatIds: StateFlow<Set<Long>> = _pinnedChatIds.asStateFlow()

    private val _pinnedTimestampsMap = MutableStateFlow<Map<Long, Long>>(emptyMap())
    val pinnedTimestampsMap: StateFlow<Map<Long, Long>> = _pinnedTimestampsMap.asStateFlow()

    private val _contextualRoutingEnabled = MutableStateFlow(true)
    val contextualRoutingEnabled: StateFlow<Boolean> = _contextualRoutingEnabled.asStateFlow()

    private val _promptFavoritesOnWake = MutableStateFlow(false)
    val promptFavoritesOnWake: StateFlow<Boolean> = _promptFavoritesOnWake.asStateFlow()

    private val _chatCategoryMap = MutableStateFlow<Map<Long, String>>(emptyMap())
    val chatCategoryMap: StateFlow<Map<Long, String>> = _chatCategoryMap.asStateFlow()

    private val _messageCategoryMap = MutableStateFlow<Map<Long, String>>(emptyMap())
    val messageCategoryMap: StateFlow<Map<Long, String>> = _messageCategoryMap.asStateFlow()

    private val _chatTagsMap = MutableStateFlow<Map<Long, Set<String>>>(emptyMap())
    val chatTagsMap: StateFlow<Map<Long, Set<String>>> = _chatTagsMap.asStateFlow()

    private val _chatPriorityMap = MutableStateFlow<Map<Long, ChatPriorityLevel>>(emptyMap())
    val chatPriorityMap: StateFlow<Map<Long, ChatPriorityLevel>> = _chatPriorityMap.asStateFlow()

    private val _activeLocationProfile = MutableStateFlow(ContextLocationProfile.AUTO_DETECT)
    val activeLocationProfile: StateFlow<ContextLocationProfile> = _activeLocationProfile.asStateFlow()

    private val _quietModeEnabled = MutableStateFlow(false)
    val quietModeEnabled: StateFlow<Boolean> = _quietModeEnabled.asStateFlow()

    private val _contextTriggerRules = MutableStateFlow<Map<ContextTriggerType, ContextChatTriggerRule>>(emptyMap())
    val contextTriggerRules: StateFlow<Map<ContextTriggerType, ContextChatTriggerRule>> = _contextTriggerRules.asStateFlow()

    private val _chatImportanceOrderMap = MutableStateFlow<Map<Long, Int>>(emptyMap())
    val chatImportanceOrderMap: StateFlow<Map<Long, Int>> = _chatImportanceOrderMap.asStateFlow()

    private val _chatAvatarMap = MutableStateFlow<Map<Long, String>>(emptyMap())
    val chatAvatarMap: StateFlow<Map<Long, String>> = _chatAvatarMap.asStateFlow()

    private val _chatInitialPromptMap = MutableStateFlow<Map<Long, String>>(emptyMap())
    val chatInitialPromptMap: StateFlow<Map<Long, String>> = _chatInitialPromptMap.asStateFlow()

    private val _wakeWordActionMap = MutableStateFlow<Map<String, WakeWordActionType>>(emptyMap())
    val wakeWordActionMap: StateFlow<Map<String, WakeWordActionType>> = _wakeWordActionMap.asStateFlow()

    private val _categoryWakeWordMap = MutableStateFlow<Map<String, String>>(emptyMap())
    val categoryWakeWordMap: StateFlow<Map<String, String>> = _categoryWakeWordMap.asStateFlow()

    private val _isStealthMode = MutableStateFlow(false)
    val isStealthMode: StateFlow<Boolean> = _isStealthMode.asStateFlow()

    private val _pinnedFriendUids = MutableStateFlow<Set<String>>(emptySet())
    val pinnedFriendUids: StateFlow<Set<String>> = _pinnedFriendUids.asStateFlow()

    private val _availableCategories = MutableStateFlow<List<String>>(DEFAULT_CHAT_CATEGORIES)
    val availableCategories: StateFlow<List<String>> = _availableCategories.asStateFlow()

    private val _lastBackupExportTimestampMs = MutableStateFlow(0L)
    val lastBackupExportTimestampMs: StateFlow<Long> = _lastBackupExportTimestampMs.asStateFlow()

    private val _lastHygieneResetResult = MutableStateFlow<HygieneResetResult?>(null)
    val lastHygieneResetResult: StateFlow<HygieneResetResult?> = _lastHygieneResetResult.asStateFlow()

    private val _lastHygieneResetMessage = MutableStateFlow<String?>(null)
    val lastHygieneResetMessage: StateFlow<String?> = _lastHygieneResetMessage.asStateFlow()

    private val _lowPowerModeEnabled = MutableStateFlow(false)
    val lowPowerModeEnabled: StateFlow<Boolean> = _lowPowerModeEnabled.asStateFlow()

    private val _screenOffBatterySaverEnabled = MutableStateFlow(false)
    val screenOffBatterySaverEnabled: StateFlow<Boolean> = _screenOffBatterySaverEnabled.asStateFlow()

    private val _offlineQuestQueueingEnabled = MutableStateFlow(false)
    val offlineQuestQueueingEnabled: StateFlow<Boolean> = _offlineQuestQueueingEnabled.asStateFlow()

    private val _customWakeWordPhrase = MutableStateFlow(DEFAULT_CUSTOM_WAKE_WORD_PHRASE)
    val customWakeWordPhrase: StateFlow<String> = _customWakeWordPhrase.asStateFlow()

    private val _customWakeWordTargetChatId = MutableStateFlow<Long?>(null)
    val customWakeWordTargetChatId: StateFlow<Long?> = _customWakeWordTargetChatId.asStateFlow()

    private val _customWakeWordTargetChatTitle = MutableStateFlow<String?>(null)
    val customWakeWordTargetChatTitle: StateFlow<String?> = _customWakeWordTargetChatTitle.asStateFlow()

    private val _customWakeWordSensitivity = MutableStateFlow(DEFAULT_CUSTOM_WAKE_WORD_SENSITIVITY)
    val customWakeWordSensitivity: StateFlow<Float> = _customWakeWordSensitivity.asStateFlow()

    private val _geminiModelTier = MutableStateFlow(GeminiModelTier.STANDARD)
    val geminiModelTier: StateFlow<GeminiModelTier> = _geminiModelTier.asStateFlow()

    private val _geminiProcessingMode = MutableStateFlow(GeminiProcessingMode.ONLINE)
    val geminiProcessingMode: StateFlow<GeminiProcessingMode> = _geminiProcessingMode.asStateFlow()

    private val _useGoogleSearch = MutableStateFlow(false)
    val useGoogleSearch: StateFlow<Boolean> = _useGoogleSearch.asStateFlow()

    private val _useGoogleMaps = MutableStateFlow(false)
    val useGoogleMaps: StateFlow<Boolean> = _useGoogleMaps.asStateFlow()

    private val _assistantVoiceEnabled = MutableStateFlow(true)
    val assistantVoiceEnabled: StateFlow<Boolean> = _assistantVoiceEnabled.asStateFlow()

    private val _assistantVoiceVolume = MutableStateFlow(1.0f)
    val assistantVoiceVolume: StateFlow<Float> = _assistantVoiceVolume.asStateFlow()

    private val _userTurnBufferLimit = MutableStateFlow(DEFAULT_USER_TURN_BUFFER_LIMIT)
    val userTurnBufferLimit: StateFlow<Int> = _userTurnBufferLimit.asStateFlow()

    private val _maxBufferTurnsState = MutableStateFlow(DEFAULT_MAX_BUFFER_TURNS)
    val maxBufferTurnsState: StateFlow<Int> = _maxBufferTurnsState.asStateFlow()

    private val _pinnedMessageIds = MutableStateFlow<Set<Long>>(emptySet())
    val pinnedMessageIds: StateFlow<Set<Long>> = _pinnedMessageIds.asStateFlow()

    private val _requireStartupLock = MutableStateFlow(false)
    val requireStartupLock: StateFlow<Boolean> = _requireStartupLock.asStateFlow()

    private val _requireVaultLock = MutableStateFlow(false)
    val requireVaultLock: StateFlow<Boolean> = _requireVaultLock.asStateFlow()

    private val _nexusOverlayMode = MutableStateFlow(DEFAULT_NEXUS_OVERLAY_MODE)
    val nexusOverlayMode: StateFlow<String> = _nexusOverlayMode.asStateFlow()

    private val _nexusWindowNormX = MutableStateFlow(0.04f)
    val nexusWindowNormX: StateFlow<Float> = _nexusWindowNormX.asStateFlow()

    private val _nexusWindowNormY = MutableStateFlow(0.14f)
    val nexusWindowNormY: StateFlow<Float> = _nexusWindowNormY.asStateFlow()

    private val _nexusTabVisible = MutableStateFlow(DEFAULT_NEXUS_TAB_VISIBLE)
    val nexusTabVisible: StateFlow<Boolean> = _nexusTabVisible.asStateFlow()

    const val DEFAULT_NEXUS_EDGE_TAB_NORM_Y = 0.22f
    const val DEFAULT_CATEGORIES_EDGE_TAB_NORM_Y = 0.56f
    private const val KEY_NEXUS_EDGE_TAB_NORM_Y = "nexus_edge_tab_norm_y"
    private const val KEY_CATEGORIES_EDGE_TAB_NORM_Y = "categories_edge_tab_norm_y"

    private val _nexusEdgeTabNormY = MutableStateFlow(DEFAULT_NEXUS_EDGE_TAB_NORM_Y)
    val nexusEdgeTabNormY: StateFlow<Float> = _nexusEdgeTabNormY.asStateFlow()

    private val _categoriesEdgeTabNormY = MutableStateFlow(DEFAULT_CATEGORIES_EDGE_TAB_NORM_Y)
    val categoriesEdgeTabNormY: StateFlow<Float> = _categoriesEdgeTabNormY.asStateFlow()

    private val _nexusQuickBarVisible = MutableStateFlow(DEFAULT_NEXUS_QUICK_BAR_VISIBLE)
    val nexusQuickBarVisible: StateFlow<Boolean> = _nexusQuickBarVisible.asStateFlow()

    private val _nexusQuickBarCollapsed = MutableStateFlow(DEFAULT_NEXUS_QUICK_BAR_COLLAPSED)
    val nexusQuickBarCollapsed: StateFlow<Boolean> = _nexusQuickBarCollapsed.asStateFlow()

    private val _chatTextSizeMode = MutableStateFlow(ChatTextSizeMode.COMPACT)
    val chatTextSizeMode: StateFlow<ChatTextSizeMode> = _chatTextSizeMode.asStateFlow()

    private val _chatLastReadMap = MutableStateFlow<Map<Long, Long>>(emptyMap())
    val chatLastReadMap: StateFlow<Map<Long, Long>> = _chatLastReadMap.asStateFlow()

    private val _syncThreadLastReadMap = MutableStateFlow<Map<String, Long>>(emptyMap())
    val syncThreadLastReadMap: StateFlow<Map<String, Long>> = _syncThreadLastReadMap.asStateFlow()

    private val _chatProfileTabVisible = MutableStateFlow(DEFAULT_CHAT_PROFILE_TAB_VISIBLE)
    val chatProfileTabVisible: StateFlow<Boolean> = _chatProfileTabVisible.asStateFlow()

    private val _chatProfileTabPinned = MutableStateFlow(DEFAULT_CHAT_PROFILE_TAB_PINNED)
    val chatProfileTabPinned: StateFlow<Boolean> = _chatProfileTabPinned.asStateFlow()

    private val _chatProfileAutoHideEnabled = MutableStateFlow(DEFAULT_CHAT_PROFILE_AUTO_HIDE_ENABLED)
    val chatProfileAutoHideEnabled: StateFlow<Boolean> = _chatProfileAutoHideEnabled.asStateFlow()

    private val _notificationDeliveryMode = MutableStateFlow(NotificationDeliveryMode.AUDIBLE)
    val notificationDeliveryMode: StateFlow<NotificationDeliveryMode> = _notificationDeliveryMode.asStateFlow()

    private val _activeCriticalDazzleAlert = MutableStateFlow<CriticalDazzleAlertState?>(null)
    val activeCriticalDazzleAlert: StateFlow<CriticalDazzleAlertState?> = _activeCriticalDazzleAlert.asStateFlow()

    private val _crashlyticsCollectionEnabled = MutableStateFlow(DEFAULT_CRASHLYTICS_COLLECTION_ENABLED)
    val crashlyticsCollectionEnabled: StateFlow<Boolean> = _crashlyticsCollectionEnabled.asStateFlow()

    private val _crashlyticsVerboseVoiceLogsEnabled = MutableStateFlow(DEFAULT_CRASHLYTICS_VERBOSE_VOICE_LOGS_ENABLED)
    val crashlyticsVerboseVoiceLogsEnabled: StateFlow<Boolean> = _crashlyticsVerboseVoiceLogsEnabled.asStateFlow()

    private val LOCAL_STUDIO_STORAGE_LIMIT_MB = longPreferencesKey(KEY_LOCAL_STUDIO_STORAGE_LIMIT_MB)
    private val STUDIO_DRIVE_UPLOAD_WIFI_ONLY = booleanPreferencesKey(KEY_STUDIO_DRIVE_UPLOAD_WIFI_ONLY)
    private val STUDIO_LIFECYCLE_LOGGING_ENABLED = booleanPreferencesKey(KEY_STUDIO_LIFECYCLE_LOGGING_ENABLED)
    private val MAX_BUFFER_TURNS_PREF = intPreferencesKey(KEY_MAX_BUFFER_TURNS)
    private val PINNED_MESSAGE_IDS_PREF = stringPreferencesKey(KEY_PINNED_MESSAGE_IDS)
    private val WAKE_SENSITIVITY_THRESHOLD_PREF = floatPreferencesKey(KEY_WAKE_WORD_SENSITIVITY_THRESHOLD)
    private val WAKE_ENV_PRESET_PREF = stringPreferencesKey(KEY_WAKE_WORD_ENVIRONMENT_PRESET)
    private val AMBIENT_NOISE_FLOOR_OFFSET_DB_PREF = floatPreferencesKey(KEY_AMBIENT_NOISE_FLOOR_OFFSET_DB)
    private val MANUAL_VAD_OFFSET_ENABLED_PREF = booleanPreferencesKey(KEY_MANUAL_VAD_OFFSET_ENABLED)
    private val MANUAL_VAD_OFFSET_TARGET_DB_PREF = floatPreferencesKey(KEY_MANUAL_VAD_OFFSET_TARGET_DB)
    private val CUSTOM_WAKE_ALIASES_PREF = stringPreferencesKey(KEY_CUSTOM_WAKE_ALIASES)
    private val DICTATION_SILENCE_THRESHOLD_SEC_PREF = intPreferencesKey(KEY_DICTATION_SILENCE_THRESHOLD_SEC)
    private val AUTO_SEND_AFTER_MANUAL_MIC_DICTATION_PREF = booleanPreferencesKey(KEY_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION)
    private val CUSTOM_DICTATION_PATTERN_ADAPTATION_PREF = booleanPreferencesKey(KEY_CUSTOM_DICTATION_PATTERN_ADAPTATION_ENABLED)

    private val _wakeWordSensitivityThresholdState = MutableStateFlow(DEFAULT_WAKE_WORD_SENSITIVITY_THRESHOLD)
    val wakeWordSensitivityThresholdState: StateFlow<Float> = _wakeWordSensitivityThresholdState.asStateFlow()

    private val _wakeWordEnvironmentPresetState = MutableStateFlow(WakeWordEnvironmentPreset.RELAXED_FAR_FIELD)
    val wakeWordEnvironmentPresetState: StateFlow<WakeWordEnvironmentPreset> = _wakeWordEnvironmentPresetState.asStateFlow()

    private val _ambientNoiseFloorOffsetDbState = MutableStateFlow(DEFAULT_AMBIENT_NOISE_FLOOR_OFFSET_DB)
    val ambientNoiseFloorOffsetDbState: StateFlow<Float> = _ambientNoiseFloorOffsetDbState.asStateFlow()

    private val _manualVadOffsetEnabledState = MutableStateFlow(DEFAULT_MANUAL_VAD_OFFSET_ENABLED)
    val manualVadOffsetEnabledState: StateFlow<Boolean> = _manualVadOffsetEnabledState.asStateFlow()

    private val _manualVadOffsetTargetDbState = MutableStateFlow(DEFAULT_MANUAL_VAD_OFFSET_TARGET_DB)
    val manualVadOffsetTargetDbState: StateFlow<Float> = _manualVadOffsetTargetDbState.asStateFlow()

    private val _customWakeAliasesState = MutableStateFlow<Set<String>>(emptySet())
    val customWakeAliasesState: StateFlow<Set<String>> = _customWakeAliasesState.asStateFlow()

    private val _dictationSilenceThresholdSecState = MutableStateFlow(DEFAULT_DICTATION_SILENCE_THRESHOLD_SEC)
    val dictationSilenceThresholdSecState: StateFlow<Int> = _dictationSilenceThresholdSecState.asStateFlow()

    private val _autoSendAfterManualMicDictationState = MutableStateFlow(DEFAULT_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION)
    private val _customDictationPatternAdaptationState = MutableStateFlow(DEFAULT_CUSTOM_DICTATION_PATTERN_ADAPTATION_ENABLED)
    val customDictationPatternAdaptationState: StateFlow<Boolean> = _customDictationPatternAdaptationState.asStateFlow()
    val autoSendAfterManualMicDictationState: StateFlow<Boolean> = _autoSendAfterManualMicDictationState.asStateFlow()

    private val _chatResponseDazzlerEnabled = MutableStateFlow(DEFAULT_CHAT_RESPONSE_DAZZLER_ENABLED)
    val chatResponseDazzlerEnabled: StateFlow<Boolean> = _chatResponseDazzlerEnabled.asStateFlow()

    private val _chatResponseDazzlerIntensity = MutableStateFlow(DazzlerWaveIntensity.SUBTLE)
    val chatResponseDazzlerIntensity: StateFlow<DazzlerWaveIntensity> = _chatResponseDazzlerIntensity.asStateFlow()

    private val _chatResponseDazzlerHapticEnabled = MutableStateFlow(DEFAULT_CHAT_RESPONSE_DAZZLER_HAPTIC_ENABLED)
    val chatResponseDazzlerHapticEnabled: StateFlow<Boolean> = _chatResponseDazzlerHapticEnabled.asStateFlow()

    private val _voiceResponseDelayMs = MutableStateFlow(DEFAULT_VOICE_RESPONSE_DELAY_MS)
    val voiceResponseDelayMs: StateFlow<Long> = _voiceResponseDelayMs.asStateFlow()

    private val _silentDebugOverlayEnabled = MutableStateFlow(DEFAULT_SILENT_DEBUG_OVERLAY_ENABLED)
    val silentDebugOverlayEnabled: StateFlow<Boolean> = _silentDebugOverlayEnabled.asStateFlow()

    private val _silentDebugHudNormX = MutableStateFlow(DEFAULT_SILENT_DEBUG_HUD_NORM_X)
    val silentDebugHudNormX: StateFlow<Float> = _silentDebugHudNormX.asStateFlow()

    private val _silentDebugHudNormY = MutableStateFlow(DEFAULT_SILENT_DEBUG_HUD_NORM_Y)
    val silentDebugHudNormY: StateFlow<Float> = _silentDebugHudNormY.asStateFlow()

    private val _wakeWordStarterPromptMap = MutableStateFlow<Map<String, String>>(emptyMap())
    val wakeWordStarterPromptMap: StateFlow<Map<String, String>> = _wakeWordStarterPromptMap.asStateFlow()

    private val _wakeWordNewChatTitleMap = MutableStateFlow<Map<String, String>>(emptyMap())
    val wakeWordNewChatTitleMap: StateFlow<Map<String, String>> = _wakeWordNewChatTitleMap.asStateFlow()

    private val CHAT_RESPONSE_DAZZLER_ENABLED_PREF = booleanPreferencesKey(KEY_CHAT_RESPONSE_DAZZLER_ENABLED)
    private val CHAT_RESPONSE_DAZZLER_INTENSITY_PREF = stringPreferencesKey(KEY_CHAT_RESPONSE_DAZZLER_INTENSITY)
    private val CHAT_RESPONSE_DAZZLER_HAPTIC_ENABLED_PREF = booleanPreferencesKey(KEY_CHAT_RESPONSE_DAZZLER_HAPTIC_ENABLED)
    private val VOICE_RESPONSE_DELAY_MS_PREF = longPreferencesKey(KEY_VOICE_RESPONSE_DELAY_MS)
    private val SILENT_DEBUG_OVERLAY_ENABLED_PREF = booleanPreferencesKey(KEY_SILENT_DEBUG_OVERLAY_ENABLED)
    private val HANDS_FREE_PILL_NORM_X_PREF = floatPreferencesKey(KEY_HANDS_FREE_PILL_NORM_X)
    private val HANDS_FREE_PILL_NORM_Y_PREF = floatPreferencesKey(KEY_HANDS_FREE_PILL_NORM_Y)
    private val SYNC_STATUS_PILL_NORM_X_PREF = floatPreferencesKey(KEY_SYNC_STATUS_PILL_NORM_X)
    private val SYNC_STATUS_PILL_NORM_Y_PREF = floatPreferencesKey(KEY_SYNC_STATUS_PILL_NORM_Y)
    private val WS_BRIDGE_PILL_NORM_X_PREF = floatPreferencesKey(KEY_WS_BRIDGE_PILL_NORM_X)
    private val WS_BRIDGE_PILL_NORM_Y_PREF = floatPreferencesKey(KEY_WS_BRIDGE_PILL_NORM_Y)
    private val PREFER_BUILT_IN_MIC_PREF = booleanPreferencesKey(KEY_PREFER_BUILT_IN_MIC)
    private val SELECTED_TTS_ENGINE_PREF = stringPreferencesKey(KEY_SELECTED_TTS_ENGINE)
    private val SELECTED_TTS_VOICE_NAME_PREF = stringPreferencesKey(KEY_SELECTED_TTS_VOICE_NAME)
    private val WAKE_WORD_DETECTED_HAPTIC_ENABLED_PREF = booleanPreferencesKey(KEY_WAKE_WORD_DETECTED_HAPTIC_ENABLED)
    private val TTS_ENGINE_SWITCH_HAPTIC_ENABLED_PREF = booleanPreferencesKey(KEY_TTS_ENGINE_SWITCH_HAPTIC_ENABLED)
    private val SELECTED_ORION_VOICE_PERSONA_PREF = stringPreferencesKey(KEY_SELECTED_ORION_VOICE_PERSONA)
    private val TTS_SENTIMENT_HAPTIC_ENABLED_PREF = booleanPreferencesKey(KEY_TTS_SENTIMENT_HAPTIC_ENABLED)
    private val TTS_SENTIMENT_HAPTIC_SCALE_PREF = floatPreferencesKey(KEY_TTS_SENTIMENT_HAPTIC_SCALE)
    private val TTS_SPEECH_RATE_PREF = floatPreferencesKey(KEY_TTS_SPEECH_RATE)
    private val TTS_SPEECH_PITCH_PREF = floatPreferencesKey(KEY_TTS_SPEECH_PITCH)
    private val DOWNLOADED_TTS_VOICE_PACKS_PREF = stringPreferencesKey(KEY_DOWNLOADED_TTS_VOICE_PACKS)
    private val OFFLINE_VOICE_SYNTHESIS_MODE_PREF = booleanPreferencesKey(KEY_OFFLINE_VOICE_SYNTHESIS_MODE)
    private val KEYWORD_DICTIONARY_RULES_PREF = stringPreferencesKey(KEY_KEYWORD_DICTIONARY_RULES)

    private val _handsFreePillNormX = MutableStateFlow(DEFAULT_HANDS_FREE_PILL_NORM_X)
    val handsFreePillNormX: StateFlow<Float> = _handsFreePillNormX.asStateFlow()

    private val _handsFreePillNormY = MutableStateFlow(DEFAULT_HANDS_FREE_PILL_NORM_Y)
    val handsFreePillNormY: StateFlow<Float> = _handsFreePillNormY.asStateFlow()

    private val _syncStatusPillNormX = MutableStateFlow(DEFAULT_SYNC_STATUS_PILL_NORM_X)
    val syncStatusPillNormX: StateFlow<Float> = _syncStatusPillNormX.asStateFlow()

    private val _syncStatusPillNormY = MutableStateFlow(DEFAULT_SYNC_STATUS_PILL_NORM_Y)
    val syncStatusPillNormY: StateFlow<Float> = _syncStatusPillNormY.asStateFlow()

    private val _wsBridgePillNormX = MutableStateFlow(DEFAULT_WS_BRIDGE_PILL_NORM_X)
    val wsBridgePillNormX: StateFlow<Float> = _wsBridgePillNormX.asStateFlow()

    private val _wsBridgePillNormY = MutableStateFlow(DEFAULT_WS_BRIDGE_PILL_NORM_Y)
    val wsBridgePillNormY: StateFlow<Float> = _wsBridgePillNormY.asStateFlow()

    private val _preferBuiltInMic = MutableStateFlow(DEFAULT_PREFER_BUILT_IN_MIC)
    val preferBuiltInMic: StateFlow<Boolean> = _preferBuiltInMic.asStateFlow()

    private val _selectedTtsEngine = MutableStateFlow(DEFAULT_SELECTED_TTS_ENGINE)
    val selectedTtsEngine: StateFlow<String> = _selectedTtsEngine.asStateFlow()

    private val _selectedTtsVoiceName = MutableStateFlow(DEFAULT_SELECTED_TTS_VOICE_NAME)
    val selectedTtsVoiceName: StateFlow<String> = _selectedTtsVoiceName.asStateFlow()

    private val _ttsSpeechRate = MutableStateFlow(DEFAULT_TTS_SPEECH_RATE)
    val ttsSpeechRate: StateFlow<Float> = _ttsSpeechRate.asStateFlow()

    private val _ttsSpeechPitch = MutableStateFlow(DEFAULT_TTS_SPEECH_PITCH)
    val ttsSpeechPitch: StateFlow<Float> = _ttsSpeechPitch.asStateFlow()

    private val _downloadedTtsVoicePacks = MutableStateFlow<Set<String>>(emptySet())
    val downloadedTtsVoicePacks: StateFlow<Set<String>> = _downloadedTtsVoicePacks.asStateFlow()

    private val _offlineVoiceSynthesisModeEnabled = MutableStateFlow(DEFAULT_OFFLINE_VOICE_SYNTHESIS_MODE)
    val offlineVoiceSynthesisModeEnabled: StateFlow<Boolean> = _offlineVoiceSynthesisModeEnabled.asStateFlow()

    private val _wakeWordDetectedHapticEnabled = MutableStateFlow(DEFAULT_WAKE_WORD_DETECTED_HAPTIC_ENABLED)
    val wakeWordDetectedHapticEnabled: StateFlow<Boolean> = _wakeWordDetectedHapticEnabled.asStateFlow()

    private val SYSTEM_ERROR_HAPTIC_ENABLED_PREF = booleanPreferencesKey(KEY_SYSTEM_ERROR_HAPTIC_ENABLED)
    private val HAS_COMPLETED_FIRST_WAKE_ONBOARDING_PREF = booleanPreferencesKey(KEY_HAS_COMPLETED_FIRST_WAKE_ONBOARDING)
    private val ZIP_IMPORT_CLOUD_UPLOAD_ENABLED_PREF = booleanPreferencesKey(KEY_ZIP_IMPORT_CLOUD_UPLOAD_ENABLED)

    private val _systemErrorHapticEnabled = MutableStateFlow(DEFAULT_SYSTEM_ERROR_HAPTIC_ENABLED)
    val systemErrorHapticEnabled: StateFlow<Boolean> = _systemErrorHapticEnabled.asStateFlow()

    private val _hasCompletedFirstWakeOnboarding = MutableStateFlow(false)
    val hasCompletedFirstWakeOnboarding: StateFlow<Boolean> = _hasCompletedFirstWakeOnboarding.asStateFlow()

    private val _zipImportCloudUploadEnabled = MutableStateFlow(false)
    val zipImportCloudUploadEnabled: StateFlow<Boolean> = _zipImportCloudUploadEnabled.asStateFlow()

    private val _ttsSentimentHapticEnabled = MutableStateFlow(DEFAULT_TTS_SENTIMENT_HAPTIC_ENABLED)
    val ttsSentimentHapticEnabled: StateFlow<Boolean> = _ttsSentimentHapticEnabled.asStateFlow()

    private val _ttsSentimentHapticScale = MutableStateFlow(DEFAULT_TTS_SENTIMENT_HAPTIC_SCALE)
    val ttsSentimentHapticScale: StateFlow<Float> = _ttsSentimentHapticScale.asStateFlow()

    private val _ttsEngineSwitchHapticEnabled = MutableStateFlow(DEFAULT_TTS_ENGINE_SWITCH_HAPTIC_ENABLED)
    val ttsEngineSwitchHapticEnabled: StateFlow<Boolean> = _ttsEngineSwitchHapticEnabled.asStateFlow()

    private val _selectedOrionVoicePersona = MutableStateFlow(DEFAULT_SELECTED_ORION_VOICE_PERSONA)
    val selectedOrionVoicePersona: StateFlow<String> = _selectedOrionVoicePersona.asStateFlow()

    private val _keywordDictionaryRules = MutableStateFlow<List<com.example.voice.KeywordDictionaryRule>>(emptyList())
    val keywordDictionaryRules: StateFlow<List<com.example.voice.KeywordDictionaryRule>> = _keywordDictionaryRules.asStateFlow()

    private val _keywordDictionaryTombstones = MutableStateFlow<Map<String, Long>>(emptyMap())
    val keywordDictionaryTombstones: StateFlow<Map<String, Long>> = _keywordDictionaryTombstones.asStateFlow()

    private val _adaptiveSamplingModeState = MutableStateFlow(AdaptiveSamplingMode.BALANCED_ADAPTIVE)
    val adaptiveSamplingModeState: StateFlow<AdaptiveSamplingMode> = _adaptiveSamplingModeState.asStateFlow()

    private val _adaptiveBackgroundSensitivityThresholdState = MutableStateFlow(
        DEFAULT_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD
    )
    val adaptiveBackgroundSensitivityThresholdState: StateFlow<Float> =
        _adaptiveBackgroundSensitivityThresholdState.asStateFlow()

    private val _smartBatterySaverEnabledState = MutableStateFlow(DEFAULT_SMART_BATTERY_SAVER_ENABLED)
    val smartBatterySaverEnabledState: StateFlow<Boolean> = _smartBatterySaverEnabledState.asStateFlow()

    private val _aggressiveBackgroundSamplingEnabledState = MutableStateFlow(
        DEFAULT_AGGRESSIVE_BACKGROUND_SAMPLING_ENABLED
    )
    val aggressiveBackgroundSamplingEnabledState: StateFlow<Boolean> =
        _aggressiveBackgroundSamplingEnabledState.asStateFlow()

    private val _adaptiveBackgroundSamplingPausedState = MutableStateFlow(
        DEFAULT_ADAPTIVE_BACKGROUND_SAMPLING_PAUSED
    )
    val adaptiveBackgroundSamplingPausedState: StateFlow<Boolean> =
        _adaptiveBackgroundSamplingPausedState.asStateFlow()

    private val _sixHourBatteryAlertThresholdPctState = MutableStateFlow(
        DEFAULT_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT
    )
    val sixHourBatteryAlertThresholdPctState: StateFlow<Float> =
        _sixHourBatteryAlertThresholdPctState.asStateFlow()

    private val _dailyBatteryDrainThresholdPctState = MutableStateFlow(
        DEFAULT_DAILY_BATTERY_DRAIN_THRESHOLD_PCT
    )
    val dailyBatteryDrainThresholdPctState: StateFlow<Float> =
        _dailyBatteryDrainThresholdPctState.asStateFlow()

    private val _softPowerThresholdNotificationEnabledState = MutableStateFlow(
        DEFAULT_SOFT_POWER_THRESHOLD_NOTIFICATION_ENABLED
    )
    val softPowerThresholdNotificationEnabledState: StateFlow<Boolean> =
        _softPowerThresholdNotificationEnabledState.asStateFlow()

    private val _softPowerNotificationThresholdPctState = MutableStateFlow(
        DEFAULT_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT
    )
    val softPowerNotificationThresholdPctState: StateFlow<Float> =
        _softPowerNotificationThresholdPctState.asStateFlow()

    private val _listeningWaveformThemeState = MutableStateFlow(ListeningWaveformTheme.HARMONIC_BARS)
    val listeningWaveformThemeState: StateFlow<ListeningWaveformTheme> = _listeningWaveformThemeState.asStateFlow()

    private val _postWakeListeningTimeoutSecState = MutableStateFlow(DEFAULT_POST_WAKE_LISTENING_TIMEOUT_SEC)
    val postWakeListeningTimeoutSecState: StateFlow<Int> = _postWakeListeningTimeoutSecState.asStateFlow()

    private val _proximityGestureMuteEnabledState = MutableStateFlow(DEFAULT_PROXIMITY_GESTURE_MUTE_ENABLED)
    val proximityGestureMuteEnabledState: StateFlow<Boolean> = _proximityGestureMuteEnabledState.asStateFlow()

    private val _assistantSpeakingHapticEnabled = MutableStateFlow(DEFAULT_ASSISTANT_SPEAKING_HAPTIC_ENABLED)
    val assistantSpeakingHapticEnabled: StateFlow<Boolean> = _assistantSpeakingHapticEnabled.asStateFlow()

    private val _hasCompletedVoiceGestureTutorial = MutableStateFlow(DEFAULT_HAS_COMPLETED_VOICE_GESTURE_TUTORIAL)
    val hasCompletedVoiceGestureTutorial: StateFlow<Boolean> = _hasCompletedVoiceGestureTutorial.asStateFlow()

    private val _backgroundSyncThrottleEnabled = MutableStateFlow(DEFAULT_BACKGROUND_SYNC_THROTTLE_ENABLED)
    val backgroundSyncThrottleEnabled: StateFlow<Boolean> = _backgroundSyncThrottleEnabled.asStateFlow()

    private val _backgroundSyncBatteryThresholdPct = MutableStateFlow(DEFAULT_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT)
    val backgroundSyncBatteryThresholdPct: StateFlow<Int> = _backgroundSyncBatteryThresholdPct.asStateFlow()

    private val MANUAL_LOW_BATTERY_SYNC_OVERRIDE_PREF = booleanPreferencesKey(KEY_MANUAL_LOW_BATTERY_SYNC_OVERRIDE)
    private val DOWNLOADED_OFFLINE_STT_PACKS_PREF = stringPreferencesKey(KEY_DOWNLOADED_OFFLINE_STT_PACKS)
    private val DOWNLOADED_OFFLINE_TTS_LANG_PACKS_PREF = stringPreferencesKey(KEY_DOWNLOADED_OFFLINE_TTS_LANG_PACKS)
    private val GEMINI_NANO_VOICE_LANGUAGE_TAG_PREF = stringPreferencesKey(KEY_GEMINI_NANO_VOICE_LANGUAGE_TAG)

    private val _manualLowBatterySyncOverride = MutableStateFlow(DEFAULT_MANUAL_LOW_BATTERY_SYNC_OVERRIDE)
    val manualLowBatterySyncOverride: StateFlow<Boolean> = _manualLowBatterySyncOverride.asStateFlow()

    private val _downloadedOfflineSttPacks = MutableStateFlow<Set<String>>(emptySet())
    val downloadedOfflineSttPacks: StateFlow<Set<String>> = _downloadedOfflineSttPacks.asStateFlow()

    private val _downloadedOfflineTtsLanguagePacks = MutableStateFlow<Set<String>>(emptySet())
    val downloadedOfflineTtsLanguagePacks: StateFlow<Set<String>> = _downloadedOfflineTtsLanguagePacks.asStateFlow()

    private val _geminiNanoVoiceLanguageTag = MutableStateFlow(DEFAULT_GEMINI_NANO_VOICE_LANGUAGE_TAG)
    val geminiNanoVoiceLanguageTag: StateFlow<String> = _geminiNanoVoiceLanguageTag.asStateFlow()

    private val ADAPTIVE_SYNC_ENABLED_PREF = booleanPreferencesKey(KEY_ADAPTIVE_SYNC_ENABLED)
    private val ADAPTIVE_SYNC_AUTO_RESET_ERROR_PREF = booleanPreferencesKey(KEY_ADAPTIVE_SYNC_AUTO_RESET_ERROR)
    private val AUTO_RESET_OVERRIDE_ON_LOW_BATTERY_PREF = booleanPreferencesKey(KEY_AUTO_RESET_OVERRIDE_ON_LOW_BATTERY)
    private val TTS_VOLUME_BOOST_ENABLED_PREF = booleanPreferencesKey(KEY_TTS_VOLUME_BOOST_ENABLED)
    private val BACKGROUND_CHARGING_FLUSH_ENABLED_PREF = booleanPreferencesKey(KEY_BACKGROUND_CHARGING_FLUSH_ENABLED)
    private val BACKGROUND_CHARGING_FLUSH_WIFI_ONLY_PREF = booleanPreferencesKey(KEY_BACKGROUND_CHARGING_FLUSH_WIFI_ONLY)
    private val ADAPTIVE_SYNC_RESET_PILL_ENABLED_PREF = booleanPreferencesKey(KEY_ADAPTIVE_SYNC_RESET_PILL_ENABLED)
    private val ADAPTIVE_SYNC_RESET_PILL_NORM_X_PREF = floatPreferencesKey(KEY_ADAPTIVE_SYNC_RESET_PILL_NORM_X)
    private val ADAPTIVE_SYNC_RESET_PILL_NORM_Y_PREF = floatPreferencesKey(KEY_ADAPTIVE_SYNC_RESET_PILL_NORM_Y)

    private val _adaptiveSyncEnabled = MutableStateFlow(DEFAULT_ADAPTIVE_SYNC_ENABLED)
    val adaptiveSyncEnabled: StateFlow<Boolean> = _adaptiveSyncEnabled.asStateFlow()

    private val _adaptiveSyncAutoResetErrorEnabled = MutableStateFlow(DEFAULT_ADAPTIVE_SYNC_AUTO_RESET_ERROR)
    val adaptiveSyncAutoResetErrorEnabled: StateFlow<Boolean> = _adaptiveSyncAutoResetErrorEnabled.asStateFlow()

    private val _autoResetOverrideOnLowBatteryEnabled = MutableStateFlow(DEFAULT_AUTO_RESET_OVERRIDE_ON_LOW_BATTERY)
    val autoResetOverrideOnLowBatteryEnabled: StateFlow<Boolean> = _autoResetOverrideOnLowBatteryEnabled.asStateFlow()

    private val _ttsVolumeBoostEnabled = MutableStateFlow(DEFAULT_TTS_VOLUME_BOOST_ENABLED)
    val ttsVolumeBoostEnabled: StateFlow<Boolean> = _ttsVolumeBoostEnabled.asStateFlow()

    private val _backgroundChargingFlushEnabled = MutableStateFlow(DEFAULT_BACKGROUND_CHARGING_FLUSH_ENABLED)
    val backgroundChargingFlushEnabled: StateFlow<Boolean> = _backgroundChargingFlushEnabled.asStateFlow()

    private val _backgroundChargingFlushWifiOnly = MutableStateFlow(DEFAULT_BACKGROUND_CHARGING_FLUSH_WIFI_ONLY)
    val backgroundChargingFlushWifiOnly: StateFlow<Boolean> = _backgroundChargingFlushWifiOnly.asStateFlow()

    private val _adaptiveSyncResetPillEnabled = MutableStateFlow(DEFAULT_ADAPTIVE_SYNC_RESET_PILL_ENABLED)
    val adaptiveSyncResetPillEnabled: StateFlow<Boolean> = _adaptiveSyncResetPillEnabled.asStateFlow()

    private val _adaptiveSyncResetPillNormX = MutableStateFlow(DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X)
    val adaptiveSyncResetPillNormX: StateFlow<Float> = _adaptiveSyncResetPillNormX.asStateFlow()

    private val _adaptiveSyncResetPillNormY = MutableStateFlow(DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y)
    val adaptiveSyncResetPillNormY: StateFlow<Float> = _adaptiveSyncResetPillNormY.asStateFlow()

    private val settingsIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var appContextRef: Context? = null

    private val _boundStudioDataStore = MutableStateFlow<DataStore<Preferences>?>(null)

    private val _localStudioStorageLimitMbState = MutableStateFlow(DEFAULT_LOCAL_STUDIO_STORAGE_LIMIT_MB)
    val localStudioStorageLimitMbState: StateFlow<Long> = _localStudioStorageLimitMbState.asStateFlow()

    private val _studioDriveUploadWifiOnlyState = MutableStateFlow(DEFAULT_STUDIO_DRIVE_UPLOAD_WIFI_ONLY)
    val studioDriveUploadWifiOnlyState: StateFlow<Boolean> = _studioDriveUploadWifiOnlyState.asStateFlow()

    private val _studioLifecycleLoggingEnabledState = MutableStateFlow(DEFAULT_STUDIO_LIFECYCLE_LOGGING_ENABLED)
    val studioLifecycleLoggingEnabledState: StateFlow<Boolean> = _studioLifecycleLoggingEnabledState.asStateFlow()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val localStudioStorageLimitMb: Flow<Long> = _boundStudioDataStore
        .flatMapLatest { dataStore ->
            if (dataStore != null) {
                dataStore.data
                    .catch { emit(emptyPreferences()) }
                    .map { preferences ->
                        val resolved = preferences[LOCAL_STUDIO_STORAGE_LIMIT_MB]
                            ?: _localStudioStorageLimitMbState.value
                        _localStudioStorageLimitMbState.value = resolved
                        resolved
                    }
            } else {
                _localStudioStorageLimitMbState
            }
        }
        .distinctUntilChanged()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val studioDriveUploadWifiOnly: Flow<Boolean> = _boundStudioDataStore
        .flatMapLatest { dataStore ->
            if (dataStore != null) {
                dataStore.data
                    .catch { emit(emptyPreferences()) }
                    .map { preferences ->
                        val resolved = preferences[STUDIO_DRIVE_UPLOAD_WIFI_ONLY]
                            ?: _studioDriveUploadWifiOnlyState.value
                        _studioDriveUploadWifiOnlyState.value = resolved
                        resolved
                    }
            } else {
                _studioDriveUploadWifiOnlyState
            }
        }
        .distinctUntilChanged()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val studioLifecycleLoggingEnabled: Flow<Boolean> = _boundStudioDataStore
        .flatMapLatest { dataStore ->
            if (dataStore != null) {
                dataStore.data
                    .catch { emit(emptyPreferences()) }
                    .map { preferences ->
                        val resolved = preferences[STUDIO_LIFECYCLE_LOGGING_ENABLED]
                            ?: _studioLifecycleLoggingEnabledState.value
                        _studioLifecycleLoggingEnabledState.value = resolved
                        resolved
                    }
            } else {
                _studioLifecycleLoggingEnabledState
            }
        }
        .distinctUntilChanged()

    private fun bindStudioDataStore(context: Context): DataStore<Preferences> {
        val appContext = context.applicationContext ?: context
        appContextRef = appContext
        val ds = appContext.studioSettingsDataStore
        if (_boundStudioDataStore.value !== ds) {
            _boundStudioDataStore.value = ds
        }
        return ds
    }

    fun observeLocalStudioStorageLimitMb(context: Context): Flow<Long> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val resolved = preferences[LOCAL_STUDIO_STORAGE_LIMIT_MB]
                    ?: prefs(context).takeIf { it.contains(KEY_LOCAL_STUDIO_STORAGE_LIMIT_MB) }
                        ?.getLong(KEY_LOCAL_STUDIO_STORAGE_LIMIT_MB, DEFAULT_LOCAL_STUDIO_STORAGE_LIMIT_MB)
                    ?: DEFAULT_LOCAL_STUDIO_STORAGE_LIMIT_MB
                _localStudioStorageLimitMbState.value = resolved
                resolved
            }
            .distinctUntilChanged()
    }

    fun observeStudioDriveUploadWifiOnly(context: Context): Flow<Boolean> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val resolved = preferences[STUDIO_DRIVE_UPLOAD_WIFI_ONLY]
                    ?: prefs(context).takeIf { it.contains(KEY_STUDIO_DRIVE_UPLOAD_WIFI_ONLY) }
                        ?.getBoolean(KEY_STUDIO_DRIVE_UPLOAD_WIFI_ONLY, DEFAULT_STUDIO_DRIVE_UPLOAD_WIFI_ONLY)
                    ?: DEFAULT_STUDIO_DRIVE_UPLOAD_WIFI_ONLY
                _studioDriveUploadWifiOnlyState.value = resolved
                resolved
            }
            .distinctUntilChanged()
    }

    fun observeStudioLifecycleLoggingEnabled(context: Context): Flow<Boolean> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val resolved = preferences[STUDIO_LIFECYCLE_LOGGING_ENABLED]
                    ?: prefs(context).takeIf { it.contains(KEY_STUDIO_LIFECYCLE_LOGGING_ENABLED) }
                        ?.getBoolean(KEY_STUDIO_LIFECYCLE_LOGGING_ENABLED, DEFAULT_STUDIO_LIFECYCLE_LOGGING_ENABLED)
                    ?: DEFAULT_STUDIO_LIFECYCLE_LOGGING_ENABLED
                _studioLifecycleLoggingEnabledState.value = resolved
                resolved
            }
            .distinctUntilChanged()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val maxBufferTurns: Flow<Int> = _boundStudioDataStore
        .flatMapLatest { dataStore ->
            if (dataStore != null) {
                dataStore.data
                    .catch { emit(emptyPreferences()) }
                    .map { preferences ->
                        val resolved = (preferences[MAX_BUFFER_TURNS_PREF] ?: _maxBufferTurnsState.value)
                            .coerceIn(MIN_CONFIGURABLE_BUFFER_TURNS, MAX_CONFIGURABLE_BUFFER_TURNS)
                        _maxBufferTurnsState.value = resolved
                        resolved
                    }
            } else {
                _maxBufferTurnsState
            }
        }
        .distinctUntilChanged()

    fun observeMaxBufferTurns(context: Context): Flow<Int> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val raw = preferences[MAX_BUFFER_TURNS_PREF]
                    ?: prefs(context).takeIf { it.contains(KEY_MAX_BUFFER_TURNS) }
                        ?.getInt(KEY_MAX_BUFFER_TURNS, DEFAULT_MAX_BUFFER_TURNS)
                    ?: DEFAULT_MAX_BUFFER_TURNS
                val resolved = raw.coerceIn(MIN_CONFIGURABLE_BUFFER_TURNS, MAX_CONFIGURABLE_BUFFER_TURNS)
                _maxBufferTurnsState.value = resolved
                resolved
            }
            .distinctUntilChanged()
    }

    fun observePinnedMessageIds(context: Context): Flow<Set<Long>> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val rawCsv = preferences[PINNED_MESSAGE_IDS_PREF]
                    ?: prefs(context).takeIf { it.contains(KEY_PINNED_MESSAGE_IDS) }
                        ?.getString(KEY_PINNED_MESSAGE_IDS, "")
                    ?: ""
                val resolved = parseFavoriteIds(rawCsv)
                _pinnedMessageIds.value = resolved
                resolved
            }
            .distinctUntilChanged()
    }

    fun observeWakeWordSensitivityThreshold(context: Context): Flow<Float> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val raw = preferences[WAKE_SENSITIVITY_THRESHOLD_PREF]
                    ?: prefs(context).takeIf { it.contains(KEY_WAKE_WORD_SENSITIVITY_THRESHOLD) }
                        ?.getFloat(KEY_WAKE_WORD_SENSITIVITY_THRESHOLD, DEFAULT_WAKE_WORD_SENSITIVITY_THRESHOLD)
                    ?: DEFAULT_WAKE_WORD_SENSITIVITY_THRESHOLD
                val resolved = raw.coerceIn(MIN_WAKE_WORD_SENSITIVITY_THRESHOLD, MAX_WAKE_WORD_SENSITIVITY_THRESHOLD)
                _wakeWordSensitivityThresholdState.value = resolved
                resolved
            }
            .distinctUntilChanged()
    }

    fun observeWakeWordEnvironmentPreset(context: Context): Flow<WakeWordEnvironmentPreset> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val raw = preferences[WAKE_ENV_PRESET_PREF]
                    ?: prefs(context).takeIf { it.contains(KEY_WAKE_WORD_ENVIRONMENT_PRESET) }
                        ?.getString(KEY_WAKE_WORD_ENVIRONMENT_PRESET, WakeWordEnvironmentPreset.RELAXED_FAR_FIELD.name)
                    ?: WakeWordEnvironmentPreset.RELAXED_FAR_FIELD.name
                val resolved = WakeWordEnvironmentPreset.fromName(raw)
                _wakeWordEnvironmentPresetState.value = resolved
                resolved
            }
            .distinctUntilChanged()
    }

    fun observeAmbientNoiseFloorOffsetDb(context: Context): Flow<Float> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val raw = preferences[AMBIENT_NOISE_FLOOR_OFFSET_DB_PREF]
                    ?: prefs(context).takeIf { it.contains(KEY_AMBIENT_NOISE_FLOOR_OFFSET_DB) }
                        ?.getFloat(KEY_AMBIENT_NOISE_FLOOR_OFFSET_DB, DEFAULT_AMBIENT_NOISE_FLOOR_OFFSET_DB)
                    ?: DEFAULT_AMBIENT_NOISE_FLOOR_OFFSET_DB
                val clamped = raw.coerceIn(MIN_AMBIENT_NOISE_FLOOR_OFFSET_DB, MAX_AMBIENT_NOISE_FLOOR_OFFSET_DB)
                _ambientNoiseFloorOffsetDbState.value = clamped
                clamped
            }
            .distinctUntilChanged()
    }

    fun observeManualVadOffsetEnabled(context: Context): Flow<Boolean> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val sp = prefs(context)
                val resolved = preferences[MANUAL_VAD_OFFSET_ENABLED_PREF]
                    ?: sp.takeIf { it.contains(KEY_MANUAL_VAD_OFFSET_ENABLED) }
                        ?.getBoolean(KEY_MANUAL_VAD_OFFSET_ENABLED, DEFAULT_MANUAL_VAD_OFFSET_ENABLED)
                    ?: (sp.getFloat(KEY_AMBIENT_NOISE_FLOOR_OFFSET_DB, 0f) > 0f)
                _manualVadOffsetEnabledState.value = resolved
                resolved
            }
            .distinctUntilChanged()
    }

    fun observeCustomWakeAliases(context: Context): Flow<Set<String>> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val raw = preferences[CUSTOM_WAKE_ALIASES_PREF]
                    ?: prefs(context).takeIf { it.contains(KEY_CUSTOM_WAKE_ALIASES) }
                        ?.getString(KEY_CUSTOM_WAKE_ALIASES, "")
                    ?: ""
                val resolved = parseCustomWakeAliases(raw)
                _customWakeAliasesState.value = resolved
                resolved
            }
            .distinctUntilChanged()
    }

    fun observeDictationSilenceThresholdSec(context: Context): Flow<Int> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val raw = preferences[DICTATION_SILENCE_THRESHOLD_SEC_PREF]
                    ?: prefs(context).takeIf { it.contains(KEY_DICTATION_SILENCE_THRESHOLD_SEC) }
                        ?.getInt(KEY_DICTATION_SILENCE_THRESHOLD_SEC, DEFAULT_DICTATION_SILENCE_THRESHOLD_SEC)
                    ?: DEFAULT_DICTATION_SILENCE_THRESHOLD_SEC
                val clamped = raw.coerceIn(MIN_DICTATION_SILENCE_THRESHOLD_SEC, MAX_DICTATION_SILENCE_THRESHOLD_SEC)
                _dictationSilenceThresholdSecState.value = clamped
                clamped
            }
            .distinctUntilChanged()
    }

    fun observeAutoSendAfterManualMicDictation(context: Context): Flow<Boolean> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val resolved = preferences[AUTO_SEND_AFTER_MANUAL_MIC_DICTATION_PREF]
                    ?: prefs(context).takeIf { it.contains(KEY_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION) }
                        ?.getBoolean(KEY_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION, DEFAULT_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION)
                    ?: DEFAULT_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION
                _autoSendAfterManualMicDictationState.value = resolved
                resolved
            }
            .distinctUntilChanged()
    }

    suspend fun setLocalStudioStorageLimitMb(limitMb: Long) {
        val sanitized = limitMb.coerceAtLeast(1L)
        _localStudioStorageLimitMbState.value = sanitized
        appContextRef?.let { ctx ->
            prefs(ctx).edit().putLong(KEY_LOCAL_STUDIO_STORAGE_LIMIT_MB, sanitized).apply()
        }
        val ds = _boundStudioDataStore.value ?: appContextRef?.let { bindStudioDataStore(it) }
        if (ds != null) {
            ds.edit { preferences ->
                preferences[LOCAL_STUDIO_STORAGE_LIMIT_MB] = sanitized
            }
        }
    }

    suspend fun setLocalStudioStorageLimitMb(context: Context, limitMb: Long) {
        bindStudioDataStore(context)
        setLocalStudioStorageLimitMb(limitMb)
    }

    fun getLocalStudioStorageLimitMb(context: Context): Long {
        ensureInitialized(context)
        return _localStudioStorageLimitMbState.value
    }

    suspend fun setStudioDriveUploadWifiOnly(wifiOnly: Boolean) {
        _studioDriveUploadWifiOnlyState.value = wifiOnly
        appContextRef?.let { ctx ->
            prefs(ctx).edit().putBoolean(KEY_STUDIO_DRIVE_UPLOAD_WIFI_ONLY, wifiOnly).apply()
        }
        val ds = _boundStudioDataStore.value ?: appContextRef?.let { bindStudioDataStore(it) }
        if (ds != null) {
            ds.edit { preferences ->
                preferences[STUDIO_DRIVE_UPLOAD_WIFI_ONLY] = wifiOnly
            }
        }
    }

    suspend fun setStudioDriveUploadWifiOnly(context: Context, wifiOnly: Boolean) {
        bindStudioDataStore(context)
        setStudioDriveUploadWifiOnly(wifiOnly)
    }

    fun isStudioDriveUploadWifiOnly(context: Context): Boolean {
        ensureInitialized(context)
        return _studioDriveUploadWifiOnlyState.value
    }

    suspend fun setStudioLifecycleLoggingEnabled(enabled: Boolean) {
        _studioLifecycleLoggingEnabledState.value = enabled
        appContextRef?.let { ctx ->
            prefs(ctx).edit().putBoolean(KEY_STUDIO_LIFECYCLE_LOGGING_ENABLED, enabled).apply()
        }
        val ds = _boundStudioDataStore.value ?: appContextRef?.let { bindStudioDataStore(it) }
        if (ds != null) {
            ds.edit { preferences ->
                preferences[STUDIO_LIFECYCLE_LOGGING_ENABLED] = enabled
            }
        }
    }

    suspend fun setStudioLifecycleLoggingEnabled(context: Context, enabled: Boolean) {
        bindStudioDataStore(context)
        setStudioLifecycleLoggingEnabled(enabled)
    }

    fun isStudioLifecycleLoggingEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _studioLifecycleLoggingEnabledState.value
    }

    fun isCrashlyticsCollectionEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _crashlyticsCollectionEnabled.value
    }

    fun setCrashlyticsCollectionEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _crashlyticsCollectionEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_CRASHLYTICS_COLLECTION_ENABLED, enabled).apply()
    }

    fun isCrashlyticsVerboseVoiceLogsEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _crashlyticsVerboseVoiceLogsEnabled.value
    }

    fun setCrashlyticsVerboseVoiceLogsEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _crashlyticsVerboseVoiceLogsEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_CRASHLYTICS_VERBOSE_VOICE_LOGS_ENABLED, enabled).apply()
    }

    val chromeSyncNetworkMode: StateFlow<com.example.bridge.ChromeSyncNetworkMode>
        get() = com.example.bridge.ChromeSyncWorker.syncNetworkMode

    val chromeSyncWifiOnly: StateFlow<Boolean>
        get() = com.example.bridge.ChromeSyncWorker.isWifiOnlySyncEnabled

    fun setChromeSyncWifiOnly(context: Context, wifiOnly: Boolean): com.example.bridge.ChromeSyncNetworkMode {
        ensureInitialized(context)
        return com.example.bridge.ChromeSyncWorker.setWifiOnlySyncConstraint(context, wifiOnly)
    }

    fun setChromeSyncNetworkMode(
        context: Context,
        mode: com.example.bridge.ChromeSyncNetworkMode
    ): com.example.bridge.ChromeSyncNetworkMode {
        ensureInitialized(context)
        return com.example.bridge.ChromeSyncWorker.setSyncNetworkMode(context, mode)
    }

    fun isChromeSyncWifiOnly(context: Context): Boolean {
        ensureInitialized(context)
        return com.example.bridge.ChromeSyncWorker.loadSavedNetworkMode(context).isWifiOnly
    }

    private val STUDIO_APP_COLOR_PALETTE_PREF = stringPreferencesKey(KEY_APP_COLOR_PALETTE)
    private val STUDIO_APP_THEME_MODE_PREF = stringPreferencesKey(KEY_APP_THEME_MODE)

    private val _appColorPaletteState = MutableStateFlow(com.example.ui.theme.AppColorPalette.HUNTER_GREEN_YELLOW_BLUE)
    val appColorPalette: StateFlow<com.example.ui.theme.AppColorPalette> = _appColorPaletteState.asStateFlow()

    private val _globalAppThemeState = MutableStateFlow(com.example.ui.theme.AppTheme.SYSTEM)
    val globalAppTheme: StateFlow<com.example.ui.theme.AppTheme> = _globalAppThemeState.asStateFlow()

    private val _hasRequestedRecordAudioBeforeState = MutableStateFlow(false)
    val hasRequestedRecordAudioBefore: StateFlow<Boolean> = _hasRequestedRecordAudioBeforeState.asStateFlow()

    fun getAppColorPalette(context: Context): com.example.ui.theme.AppColorPalette {
        ensureInitialized(context)
        val raw = prefs(context).getString(
            KEY_APP_COLOR_PALETTE,
            com.example.ui.theme.AppColorPalette.HUNTER_GREEN_YELLOW_BLUE.name
        )
        val resolved = com.example.ui.theme.AppColorPalette.fromName(raw)
        _appColorPaletteState.value = resolved
        return resolved
    }

    fun setAppColorPalette(context: Context, palette: com.example.ui.theme.AppColorPalette) {
        ensureInitialized(context)
        _appColorPaletteState.value = palette
        prefs(context).edit().putString(KEY_APP_COLOR_PALETTE, palette.name).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[STUDIO_APP_COLOR_PALETTE_PREF] = palette.name
                }
            }
        }
    }

    fun getGlobalAppTheme(context: Context): com.example.ui.theme.AppTheme {
        ensureInitialized(context)
        val raw = prefs(context).getString(KEY_APP_THEME_MODE, null)
            ?: context.getSharedPreferences("gemini_wake_prefs", Context.MODE_PRIVATE)
                .getString("app_theme", com.example.ui.theme.AppTheme.SYSTEM.name)
        val resolved = runCatching {
            com.example.ui.theme.AppTheme.valueOf(raw ?: com.example.ui.theme.AppTheme.SYSTEM.name)
        }.getOrDefault(com.example.ui.theme.AppTheme.SYSTEM)
        _globalAppThemeState.value = resolved
        return resolved
    }

    fun setGlobalAppTheme(context: Context, theme: com.example.ui.theme.AppTheme) {
        ensureInitialized(context)
        _globalAppThemeState.value = theme
        prefs(context).edit().putString(KEY_APP_THEME_MODE, theme.name).apply()
        context.getSharedPreferences("gemini_wake_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("app_theme", theme.name)
            .apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[STUDIO_APP_THEME_MODE_PREF] = theme.name
                }
            }
        }
    }

    fun hasRequestedRecordAudioBefore(context: Context): Boolean {
        ensureInitialized(context)
        val flag = prefs(context).getBoolean(KEY_HAS_REQUESTED_RECORD_AUDIO_BEFORE, false)
        _hasRequestedRecordAudioBeforeState.value = flag
        return flag
    }

    fun markRecordAudioPermissionRequested(context: Context) {
        ensureInitialized(context)
        _hasRequestedRecordAudioBeforeState.value = true
        prefs(context).edit().putBoolean(KEY_HAS_REQUESTED_RECORD_AUDIO_BEFORE, true).apply()
    }

    fun resetRecordAudioPermissionRequested(context: Context) {
        ensureInitialized(context)
        _hasRequestedRecordAudioBeforeState.value = false
        prefs(context).edit().putBoolean(KEY_HAS_REQUESTED_RECORD_AUDIO_BEFORE, false).apply()
    }

    fun getHandsFreePillNormalizedOffset(context: Context): Pair<Float, Float> {
        ensureInitialized(context)
        val sp = prefs(context)
        val x = sp.getFloat(KEY_HANDS_FREE_PILL_NORM_X, DEFAULT_HANDS_FREE_PILL_NORM_X).coerceIn(0f, 1f)
        val y = sp.getFloat(KEY_HANDS_FREE_PILL_NORM_Y, DEFAULT_HANDS_FREE_PILL_NORM_Y).coerceIn(0f, 1f)
        _handsFreePillNormX.value = x
        _handsFreePillNormY.value = y
        return x to y
    }

    fun setHandsFreePillNormalizedOffset(context: Context, normX: Float, normY: Float) {
        ensureInitialized(context)
        val clampedX = normX.coerceIn(0f, 1f)
        val clampedY = normY.coerceIn(0f, 1f)
        _handsFreePillNormX.value = clampedX
        _handsFreePillNormY.value = clampedY
        prefs(context).edit()
            .putFloat(KEY_HANDS_FREE_PILL_NORM_X, clampedX)
            .putFloat(KEY_HANDS_FREE_PILL_NORM_Y, clampedY)
            .apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[HANDS_FREE_PILL_NORM_X_PREF] = clampedX
                    preferences[HANDS_FREE_PILL_NORM_Y_PREF] = clampedY
                }
            }
        }
    }

    fun resetHandsFreePillNormalizedOffset(context: Context) {
        setHandsFreePillNormalizedOffset(
            context = context,
            normX = DEFAULT_HANDS_FREE_PILL_NORM_X,
            normY = DEFAULT_HANDS_FREE_PILL_NORM_Y
        )
    }

    fun getSyncStatusPillNormalizedOffset(context: Context): Pair<Float, Float> {
        ensureInitialized(context)
        val sp = prefs(context)
        val x = sp.getFloat(KEY_SYNC_STATUS_PILL_NORM_X, DEFAULT_SYNC_STATUS_PILL_NORM_X).coerceIn(0f, 1f)
        val y = sp.getFloat(KEY_SYNC_STATUS_PILL_NORM_Y, DEFAULT_SYNC_STATUS_PILL_NORM_Y).coerceIn(0f, 1f)
        _syncStatusPillNormX.value = x
        _syncStatusPillNormY.value = y
        return x to y
    }

    fun setSyncStatusPillNormalizedOffset(context: Context, normX: Float, normY: Float) {
        ensureInitialized(context)
        val clampedX = if (normX.isNaN()) DEFAULT_SYNC_STATUS_PILL_NORM_X else normX.coerceIn(0f, 1f)
        val clampedY = if (normY.isNaN()) DEFAULT_SYNC_STATUS_PILL_NORM_Y else normY.coerceIn(0f, 1f)
        _syncStatusPillNormX.value = clampedX
        _syncStatusPillNormY.value = clampedY
        prefs(context).edit()
            .putFloat(KEY_SYNC_STATUS_PILL_NORM_X, clampedX)
            .putFloat(KEY_SYNC_STATUS_PILL_NORM_Y, clampedY)
            .apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[SYNC_STATUS_PILL_NORM_X_PREF] = clampedX
                    preferences[SYNC_STATUS_PILL_NORM_Y_PREF] = clampedY
                }
            }
        }
    }

    fun resetSyncStatusPillNormalizedOffset(context: Context) {
        setSyncStatusPillNormalizedOffset(
            context = context,
            normX = DEFAULT_SYNC_STATUS_PILL_NORM_X,
            normY = DEFAULT_SYNC_STATUS_PILL_NORM_Y
        )
    }

    fun getWsBridgePillNormalizedOffset(context: Context): Pair<Float, Float> {
        ensureInitialized(context)
        val sp = prefs(context)
        val x = sp.getFloat(KEY_WS_BRIDGE_PILL_NORM_X, DEFAULT_WS_BRIDGE_PILL_NORM_X).coerceIn(0f, 1f)
        val y = sp.getFloat(KEY_WS_BRIDGE_PILL_NORM_Y, DEFAULT_WS_BRIDGE_PILL_NORM_Y).coerceIn(0f, 1f)
        _wsBridgePillNormX.value = x
        _wsBridgePillNormY.value = y
        return x to y
    }

    fun setWsBridgePillNormalizedOffset(context: Context, normX: Float, normY: Float) {
        ensureInitialized(context)
        val clampedX = if (normX.isNaN()) DEFAULT_WS_BRIDGE_PILL_NORM_X else normX.coerceIn(0f, 1f)
        val clampedY = if (normY.isNaN()) DEFAULT_WS_BRIDGE_PILL_NORM_Y else normY.coerceIn(0f, 1f)
        _wsBridgePillNormX.value = clampedX
        _wsBridgePillNormY.value = clampedY
        prefs(context).edit()
            .putFloat(KEY_WS_BRIDGE_PILL_NORM_X, clampedX)
            .putFloat(KEY_WS_BRIDGE_PILL_NORM_Y, clampedY)
            .apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[WS_BRIDGE_PILL_NORM_X_PREF] = clampedX
                    preferences[WS_BRIDGE_PILL_NORM_Y_PREF] = clampedY
                }
            }
        }
    }

    fun resetWsBridgePillNormalizedOffset(context: Context) {
        setWsBridgePillNormalizedOffset(
            context = context,
            normX = DEFAULT_WS_BRIDGE_PILL_NORM_X,
            normY = DEFAULT_WS_BRIDGE_PILL_NORM_Y
        )
    }

    fun isPreferBuiltInMicEnabled(context: Context): Boolean {
        ensureInitialized(context)
        val enabled = prefs(context).getBoolean(KEY_PREFER_BUILT_IN_MIC, DEFAULT_PREFER_BUILT_IN_MIC)
        _preferBuiltInMic.value = enabled
        return enabled
    }

    fun setPreferBuiltInMicEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _preferBuiltInMic.value = enabled
        prefs(context).edit().putBoolean(KEY_PREFER_BUILT_IN_MIC, enabled).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[PREFER_BUILT_IN_MIC_PREF] = enabled
                }
            }
        }
    }

    fun getSelectedTtsEngine(context: Context): String {
        ensureInitialized(context)
        val engine = prefs(context).getString(KEY_SELECTED_TTS_ENGINE, DEFAULT_SELECTED_TTS_ENGINE)
            ?.trim()
            .orEmpty()
            .ifBlank { DEFAULT_SELECTED_TTS_ENGINE }
        _selectedTtsEngine.value = engine
        return engine
    }

    fun setSelectedTtsEngine(context: Context, enginePackage: String) {
        ensureInitialized(context)
        val sanitized = enginePackage.trim()
        val changed = _selectedTtsEngine.value != sanitized
        _selectedTtsEngine.value = sanitized
        prefs(context).edit().putString(KEY_SELECTED_TTS_ENGINE, sanitized).apply()
        if (changed) {
            com.example.voice.PredictiveNeuralTtsPreloader.invalidateCache(context, "engine_changed:$sanitized")
        }
        val appCtx = context.applicationContext ?: context
        if (changed) {
            LocalSettingsAndVoiceStore.updateAndPersist(appCtx) { state ->
                state.copy(selectedTtsEngine = sanitized)
            }
        }
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[SELECTED_TTS_ENGINE_PREF] = sanitized
                }
            }
        }
    }

    fun getSelectedTtsVoiceName(context: Context): String {
        ensureInitialized(context)
        val voiceName = prefs(context).getString(KEY_SELECTED_TTS_VOICE_NAME, DEFAULT_SELECTED_TTS_VOICE_NAME)
            ?.trim()
            .orEmpty()
        _selectedTtsVoiceName.value = voiceName
        return voiceName
    }

    fun observeHandsFreePillNormalizedOffset(context: Context): Flow<Pair<Float, Float>> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val sp = prefs(context)
                val rawX = preferences[HANDS_FREE_PILL_NORM_X_PREF]
                    ?: sp.takeIf { it.contains(KEY_HANDS_FREE_PILL_NORM_X) }
                        ?.getFloat(KEY_HANDS_FREE_PILL_NORM_X, DEFAULT_HANDS_FREE_PILL_NORM_X)
                    ?: DEFAULT_HANDS_FREE_PILL_NORM_X
                val rawY = preferences[HANDS_FREE_PILL_NORM_Y_PREF]
                    ?: sp.takeIf { it.contains(KEY_HANDS_FREE_PILL_NORM_Y) }
                        ?.getFloat(KEY_HANDS_FREE_PILL_NORM_Y, DEFAULT_HANDS_FREE_PILL_NORM_Y)
                    ?: DEFAULT_HANDS_FREE_PILL_NORM_Y
                val clampedX = if (rawX.isNaN()) DEFAULT_HANDS_FREE_PILL_NORM_X else rawX.coerceIn(0f, 1f)
                val clampedY = if (rawY.isNaN()) DEFAULT_HANDS_FREE_PILL_NORM_Y else rawY.coerceIn(0f, 1f)
                _handsFreePillNormX.value = clampedX
                _handsFreePillNormY.value = clampedY
                clampedX to clampedY
            }
            .distinctUntilChanged()
    }

    suspend fun saveHandsFreePillNormalizedOffsetToDataStore(
        context: Context,
        normX: Float,
        normY: Float
    ): Pair<Float, Float> {
        ensureInitialized(context)
        val clampedX = if (normX.isNaN()) DEFAULT_HANDS_FREE_PILL_NORM_X else normX.coerceIn(0f, 1f)
        val clampedY = if (normY.isNaN()) DEFAULT_HANDS_FREE_PILL_NORM_Y else normY.coerceIn(0f, 1f)
        _handsFreePillNormX.value = clampedX
        _handsFreePillNormY.value = clampedY
        prefs(context).edit()
            .putFloat(KEY_HANDS_FREE_PILL_NORM_X, clampedX)
            .putFloat(KEY_HANDS_FREE_PILL_NORM_Y, clampedY)
            .apply()
        val ds = bindStudioDataStore(context)
        runCatching {
            ds.edit { preferences ->
                preferences[HANDS_FREE_PILL_NORM_X_PREF] = clampedX
                preferences[HANDS_FREE_PILL_NORM_Y_PREF] = clampedY
            }
        }
        return clampedX to clampedY
    }

    fun setSelectedTtsVoiceName(context: Context, voiceName: String) {
        ensureInitialized(context)
        val sanitized = voiceName.trim()
        val changed = _selectedTtsVoiceName.value != sanitized
        _selectedTtsVoiceName.value = sanitized
        prefs(context).edit().putString(KEY_SELECTED_TTS_VOICE_NAME, sanitized).apply()
        if (changed) {
            com.example.voice.PredictiveNeuralTtsPreloader.invalidateCache(context, "voice_changed:$sanitized")
        }
        val appCtx = context.applicationContext ?: context
        if (changed) {
            LocalSettingsAndVoiceStore.updateAndPersist(appCtx) { state ->
                state.copy(selectedTtsVoiceName = sanitized)
            }
        }
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[SELECTED_TTS_VOICE_NAME_PREF] = sanitized
                }
            }
        }
    }

    fun getTtsSpeechRate(context: Context): Float {
        ensureInitialized(context)
        val raw = prefs(context).getFloat(KEY_TTS_SPEECH_RATE, DEFAULT_TTS_SPEECH_RATE)
        val clamped = if (raw.isNaN()) DEFAULT_TTS_SPEECH_RATE else raw.coerceIn(MIN_TTS_SPEECH_RATE, MAX_TTS_SPEECH_RATE)
        _ttsSpeechRate.value = clamped
        return clamped
    }

    fun setTtsSpeechRate(context: Context, rate: Float) {
        ensureInitialized(context)
        val clamped = if (rate.isNaN()) DEFAULT_TTS_SPEECH_RATE else rate.coerceIn(MIN_TTS_SPEECH_RATE, MAX_TTS_SPEECH_RATE)
        val changed = kotlin.math.abs(_ttsSpeechRate.value - clamped) >= 0.005f
        _ttsSpeechRate.value = clamped
        prefs(context).edit().putFloat(KEY_TTS_SPEECH_RATE, clamped).apply()
        if (changed) {
            com.example.voice.PredictiveNeuralTtsPreloader.invalidateCache(context, "rate_changed:$clamped")
        }
        val appCtx = context.applicationContext ?: context
        if (changed) {
            LocalSettingsAndVoiceStore.updateAndPersist(appCtx) { state ->
                state.copy(ttsSpeechRate = clamped)
            }
        }
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[TTS_SPEECH_RATE_PREF] = clamped
                }
            }
        }
    }

    fun getTtsSpeechPitch(context: Context): Float {
        ensureInitialized(context)
        val raw = prefs(context).getFloat(KEY_TTS_SPEECH_PITCH, DEFAULT_TTS_SPEECH_PITCH)
        val clamped = if (raw.isNaN()) DEFAULT_TTS_SPEECH_PITCH else raw.coerceIn(MIN_TTS_SPEECH_PITCH, MAX_TTS_SPEECH_PITCH)
        _ttsSpeechPitch.value = clamped
        return clamped
    }

    fun setTtsSpeechPitch(context: Context, pitch: Float) {
        ensureInitialized(context)
        val clamped = if (pitch.isNaN()) DEFAULT_TTS_SPEECH_PITCH else pitch.coerceIn(MIN_TTS_SPEECH_PITCH, MAX_TTS_SPEECH_PITCH)
        val changed = kotlin.math.abs(_ttsSpeechPitch.value - clamped) >= 0.005f
        _ttsSpeechPitch.value = clamped
        prefs(context).edit().putFloat(KEY_TTS_SPEECH_PITCH, clamped).apply()
        if (changed) {
            com.example.voice.PredictiveNeuralTtsPreloader.invalidateCache(context, "pitch_changed:$clamped")
        }
        val appCtx = context.applicationContext ?: context
        if (changed) {
            LocalSettingsAndVoiceStore.updateAndPersist(appCtx) { state ->
                state.copy(ttsSpeechPitch = clamped)
            }
        }
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[TTS_SPEECH_PITCH_PREF] = clamped
                }
            }
        }
    }

    fun getDownloadedTtsVoicePacks(context: Context): Set<String> {
        ensureInitialized(context)
        val raw = prefs(context).getString(KEY_DOWNLOADED_TTS_VOICE_PACKS, "").orEmpty()
        val parsed = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        _downloadedTtsVoicePacks.value = parsed
        return parsed
    }

    fun setDownloadedTtsVoicePacks(context: Context, packIds: Set<String>) {
        ensureInitialized(context)
        val sanitized = packIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val serialized = sanitized.sorted().joinToString(",")
        _downloadedTtsVoicePacks.value = sanitized
        prefs(context).edit().putString(KEY_DOWNLOADED_TTS_VOICE_PACKS, serialized).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[DOWNLOADED_TTS_VOICE_PACKS_PREF] = serialized
                }
            }
        }
    }

    fun isWakeWordDetectedHapticEnabled(context: Context): Boolean {
        ensureInitialized(context)
        val enabled = prefs(context).getBoolean(
            KEY_WAKE_WORD_DETECTED_HAPTIC_ENABLED,
            DEFAULT_WAKE_WORD_DETECTED_HAPTIC_ENABLED
        )
        _wakeWordDetectedHapticEnabled.value = enabled
        return enabled
    }

    fun setWakeWordDetectedHapticEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _wakeWordDetectedHapticEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_WAKE_WORD_DETECTED_HAPTIC_ENABLED, enabled).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[WAKE_WORD_DETECTED_HAPTIC_ENABLED_PREF] = enabled
                }
            }
        }
    }

    fun isSystemErrorHapticEnabled(context: Context): Boolean {
        ensureInitialized(context)
        val enabled = prefs(context).getBoolean(
            KEY_SYSTEM_ERROR_HAPTIC_ENABLED,
            DEFAULT_SYSTEM_ERROR_HAPTIC_ENABLED
        )
        _systemErrorHapticEnabled.value = enabled
        return enabled
    }

    fun setSystemErrorHapticEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _systemErrorHapticEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_SYSTEM_ERROR_HAPTIC_ENABLED, enabled).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[SYSTEM_ERROR_HAPTIC_ENABLED_PREF] = enabled
                }
            }
        }
    }

    fun hasCompletedFirstWakeOnboarding(context: Context): Boolean {
        ensureInitialized(context)
        val sp = prefs(context)
        val explicit = sp.getBoolean(KEY_HAS_COMPLETED_FIRST_WAKE_ONBOARDING, false)
        val hasCustomPhraseSaved = sp.contains(KEY_CUSTOM_WAKE_WORD_PHRASE)
        val resolved = explicit || hasCustomPhraseSaved
        _hasCompletedFirstWakeOnboarding.value = resolved
        return resolved
    }

    fun setHasCompletedFirstWakeOnboarding(context: Context, completed: Boolean) {
        ensureInitialized(context)
        _hasCompletedFirstWakeOnboarding.value = completed
        prefs(context).edit().putBoolean(KEY_HAS_COMPLETED_FIRST_WAKE_ONBOARDING, completed).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[HAS_COMPLETED_FIRST_WAKE_ONBOARDING_PREF] = completed
                }
            }
        }
    }

    fun isZipImportCloudUploadEnabled(context: Context): Boolean {
        ensureInitialized(context)
        val enabled = prefs(context).getBoolean(KEY_ZIP_IMPORT_CLOUD_UPLOAD_ENABLED, false)
        _zipImportCloudUploadEnabled.value = enabled
        return enabled
    }

    fun setZipImportCloudUploadEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _zipImportCloudUploadEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_ZIP_IMPORT_CLOUD_UPLOAD_ENABLED, enabled).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[ZIP_IMPORT_CLOUD_UPLOAD_ENABLED_PREF] = enabled
                }
            }
        }
    }

    fun isTtsEngineSwitchHapticEnabled(context: Context): Boolean {
        ensureInitialized(context)
        val enabled = prefs(context).getBoolean(
            KEY_TTS_ENGINE_SWITCH_HAPTIC_ENABLED,
            DEFAULT_TTS_ENGINE_SWITCH_HAPTIC_ENABLED
        )
        _ttsEngineSwitchHapticEnabled.value = enabled
        return enabled
    }

    fun setTtsEngineSwitchHapticEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _ttsEngineSwitchHapticEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_TTS_ENGINE_SWITCH_HAPTIC_ENABLED, enabled).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[TTS_ENGINE_SWITCH_HAPTIC_ENABLED_PREF] = enabled
                }
            }
        }
    }

    fun getSelectedOrionVoicePersona(context: Context): String {
        ensureInitialized(context)
        val persona = prefs(context).getString(
            KEY_SELECTED_ORION_VOICE_PERSONA,
            DEFAULT_SELECTED_ORION_VOICE_PERSONA
        )?.trim().orEmpty().ifBlank { DEFAULT_SELECTED_ORION_VOICE_PERSONA }
        _selectedOrionVoicePersona.value = persona
        return persona
    }

    fun setSelectedOrionVoicePersona(context: Context, persona: String) {
        ensureInitialized(context)
        val sanitized = persona.trim().ifBlank { DEFAULT_SELECTED_ORION_VOICE_PERSONA }
        val changed = _selectedOrionVoicePersona.value != sanitized
        _selectedOrionVoicePersona.value = sanitized
        prefs(context).edit().putString(KEY_SELECTED_ORION_VOICE_PERSONA, sanitized).apply()
        val appCtx = context.applicationContext ?: context
        if (changed) {
            LocalSettingsAndVoiceStore.updateAndPersist(appCtx) { state ->
                state.copy(selectedNeuralVoiceProfile = sanitized)
            }
        }
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[SELECTED_ORION_VOICE_PERSONA_PREF] = sanitized
                }
            }
        }
    }

    fun isTtsSentimentHapticEnabled(context: Context): Boolean {
        ensureInitialized(context)
        val enabled = prefs(context).getBoolean(
            KEY_TTS_SENTIMENT_HAPTIC_ENABLED,
            DEFAULT_TTS_SENTIMENT_HAPTIC_ENABLED
        )
        _ttsSentimentHapticEnabled.value = enabled
        return enabled
    }

    fun setTtsSentimentHapticEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _ttsSentimentHapticEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_TTS_SENTIMENT_HAPTIC_ENABLED, enabled).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[TTS_SENTIMENT_HAPTIC_ENABLED_PREF] = enabled
                }
            }
        }
    }

    fun getTtsSentimentHapticScale(context: Context): Float {
        ensureInitialized(context)
        val scale = prefs(context).getFloat(
            KEY_TTS_SENTIMENT_HAPTIC_SCALE,
            DEFAULT_TTS_SENTIMENT_HAPTIC_SCALE
        ).coerceIn(0.25f, 1.50f)
        _ttsSentimentHapticScale.value = scale
        return scale
    }

    fun setTtsSentimentHapticScale(context: Context, scale: Float) {
        ensureInitialized(context)
        val clamped = scale.coerceIn(0.25f, 1.50f)
        _ttsSentimentHapticScale.value = clamped
        prefs(context).edit().putFloat(KEY_TTS_SENTIMENT_HAPTIC_SCALE, clamped).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[TTS_SENTIMENT_HAPTIC_SCALE_PREF] = clamped
                }
            }
        }
    }

    fun getKeywordDictionaryRules(context: Context): List<com.example.voice.KeywordDictionaryRule> {
        ensureInitialized(context)
        return _keywordDictionaryRules.value
    }

    fun getKeywordDictionaryTombstones(context: Context): Map<String, Long> {
        ensureInitialized(context)
        return _keywordDictionaryTombstones.value
    }

    fun saveKeywordDictionaryRules(
        context: Context,
        rules: List<com.example.voice.KeywordDictionaryRule>,
        tombstones: Map<String, Long> = _keywordDictionaryTombstones.value,
        scheduleCloudSync: Boolean = true
    ) {
        ensureInitialized(context)
        val activeOnly = rules.filter { !it.isDeleted }
        val json = com.example.voice.KeywordDictionaryEngine.rulesToJson(activeOnly)
        val tombJson = org.json.JSONObject().apply {
            tombstones.forEach { (id, ts) -> put(id, ts) }
        }.toString()
        _keywordDictionaryRules.value = activeOnly
        _keywordDictionaryTombstones.value = tombstones
        prefs(context).edit()
            .putString(KEY_KEYWORD_DICTIONARY_RULES, json)
            .putString(KEY_KEYWORD_DICTIONARY_TOMBSTONES, tombJson)
            .apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[KEYWORD_DICTIONARY_RULES_PREF] = json
                }
            }
        }
        if (scheduleCloudSync) {
            com.example.voice.WakeAndKeywordCloudSyncEngine.scheduleSyncAfterLocalEdit(
                context = appCtx,
                reason = "keyword_dictionary_edit"
            )
        }
    }

    fun replaceMergedKeywordDictionaryState(
        context: Context,
        activeRules: List<com.example.voice.KeywordDictionaryRule>,
        tombstones: Map<String, Long>
    ) {
        saveKeywordDictionaryRules(
            context = context,
            rules = activeRules,
            tombstones = tombstones,
            scheduleCloudSync = false
        )
    }

    fun upsertKeywordDictionaryRule(
        context: Context,
        rule: com.example.voice.KeywordDictionaryRule
    ): List<com.example.voice.KeywordDictionaryRule> {
        val nowMs = System.currentTimeMillis()
        val stamped = rule.copy(updatedAtMs = nowMs, isDeleted = false)
        val current = getKeywordDictionaryRules(context).toMutableList()
        val idx = current.indexOfFirst { it.id == stamped.id }
        if (idx >= 0) {
            current[idx] = stamped
        } else {
            current.add(0, stamped)
        }
        val cleanTombstones = _keywordDictionaryTombstones.value.toMutableMap().apply {
            remove(stamped.id)
        }
        saveKeywordDictionaryRules(context, current, cleanTombstones, scheduleCloudSync = true)
        return current
    }

    fun deleteKeywordDictionaryRule(
        context: Context,
        ruleId: String
    ): List<com.example.voice.KeywordDictionaryRule> {
        val nowMs = System.currentTimeMillis()
        val updated = getKeywordDictionaryRules(context).filterNot { it.id == ruleId }
        val updatedTombstones = _keywordDictionaryTombstones.value.toMutableMap().apply {
            put(ruleId, nowMs)
        }
        saveKeywordDictionaryRules(context, updated, updatedTombstones, scheduleCloudSync = true)
        return updated
    }

    fun toggleKeywordDictionaryRuleEnabled(
        context: Context,
        ruleId: String,
        enabled: Boolean
    ): List<com.example.voice.KeywordDictionaryRule> {
        val nowMs = System.currentTimeMillis()
        val updated = getKeywordDictionaryRules(context).map { rule ->
            if (rule.id == ruleId) rule.copy(isEnabled = enabled, updatedAtMs = nowMs) else rule
        }
        saveKeywordDictionaryRules(context, updated, _keywordDictionaryTombstones.value, scheduleCloudSync = true)
        return updated
    }

    fun recordKeywordDictionaryRuleHit(
        context: Context,
        ruleId: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val updated = getKeywordDictionaryRules(context).map { rule ->
            if (rule.id == ruleId) {
                rule.copy(hitCount = rule.hitCount + 1, lastTriggeredAtMs = nowMs, updatedAtMs = nowMs)
            } else {
                rule
            }
        }
        saveKeywordDictionaryRules(context, updated, _keywordDictionaryTombstones.value, scheduleCloudSync = true)
    }

    fun installDefaultKeywordDictionaryPresets(context: Context): List<com.example.voice.KeywordDictionaryRule> {
        val current = getKeywordDictionaryRules(context)
        val existingIds = current.map { it.id }.toSet()
        val existingTerms = current.map { it.keyword.trim().lowercase(java.util.Locale.US) }.toSet()
        val nowMs = System.currentTimeMillis()
        val additions = com.example.voice.KeywordDictionaryEngine.buildDefaultPresetRules().filter { preset ->
            preset.id !in existingIds && preset.keyword.trim().lowercase(java.util.Locale.US) !in existingTerms
        }.map { it.copy(createdAtMs = nowMs, updatedAtMs = nowMs) }
        val merged = current + additions
        saveKeywordDictionaryRules(context, merged, _keywordDictionaryTombstones.value, scheduleCloudSync = true)
        return merged
    }

    @Volatile
    private var isInitialized = false

    @androidx.annotation.VisibleForTesting
    fun resetForTest(context: Context? = null) {
        synchronized(this) {
            isInitialized = false
            val targetContext = (context?.applicationContext ?: context) ?: appContextRef
            targetContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                ?.edit()
                ?.clear()
                ?.commit()
            _postWakeListeningTimeoutSecState.value = DEFAULT_POST_WAKE_LISTENING_TIMEOUT_SEC
            _proximityGestureMuteEnabledState.value = DEFAULT_PROXIMITY_GESTURE_MUTE_ENABLED
            _ttsSpeechPitch.value = DEFAULT_TTS_SPEECH_PITCH
            _listeningWaveformThemeState.value = ListeningWaveformTheme.HARMONIC_BARS
            _adaptiveSamplingModeState.value = AdaptiveSamplingMode.BALANCED_ADAPTIVE
            _assistantSpeakingHapticEnabled.value = DEFAULT_ASSISTANT_SPEAKING_HAPTIC_ENABLED
            _hasCompletedVoiceGestureTutorial.value = DEFAULT_HAS_COMPLETED_VOICE_GESTURE_TUTORIAL
            _backgroundSyncThrottleEnabled.value = DEFAULT_BACKGROUND_SYNC_THROTTLE_ENABLED
            _backgroundSyncBatteryThresholdPct.value = DEFAULT_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT
            _manualLowBatterySyncOverride.value = DEFAULT_MANUAL_LOW_BATTERY_SYNC_OVERRIDE
            _downloadedOfflineSttPacks.value = emptySet()
            _downloadedOfflineTtsLanguagePacks.value = emptySet()
            _geminiNanoVoiceLanguageTag.value = DEFAULT_GEMINI_NANO_VOICE_LANGUAGE_TAG
            _adaptiveSyncEnabled.value = DEFAULT_ADAPTIVE_SYNC_ENABLED
            _adaptiveSyncAutoResetErrorEnabled.value = DEFAULT_ADAPTIVE_SYNC_AUTO_RESET_ERROR
            _autoResetOverrideOnLowBatteryEnabled.value = DEFAULT_AUTO_RESET_OVERRIDE_ON_LOW_BATTERY
            _ttsVolumeBoostEnabled.value = DEFAULT_TTS_VOLUME_BOOST_ENABLED
            com.example.voice.AudioStateMediator.setTtsVolumeBoostEnabled(
                enabled = DEFAULT_TTS_VOLUME_BOOST_ENABLED,
                source = "settings_reset"
            )
            com.example.voice.AudioStateMediator.setBaseTtsOutputVolume(
                volume = 1.0f,
                source = "settings_reset"
            )
        }
    }

    private fun prefs(context: Context): SharedPreferences {
        val appContext = context.applicationContext ?: context
        appContextRef = appContext
        return appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /**
     * Hydrates reactive state flows from SharedPreferences on app startup.
     */
    fun ensureInitialized(context: Context) {
        bindStudioDataStore(context)
        if (isInitialized) return
        synchronized(this) {
            if (isInitialized) return
            val sp = prefs(context)
            val now = System.currentTimeMillis()
            if (!sp.contains(KEY_FIRST_INSTALL_TIMESTAMP_MS)) {
                sp.edit().putLong(KEY_FIRST_INSTALL_TIMESTAMP_MS, now).apply()
            }
            _favoriteChatIds.value = parseFavoriteIds(sp.getString(KEY_FAVORITE_CHAT_IDS, ""))
            _pinnedChatIds.value = parseFavoriteIds(sp.getString(KEY_PINNED_CHAT_IDS, ""))
            _pinnedTimestampsMap.value = parseTimestampMap(sp.getString(KEY_PINNED_TIMESTAMPS_MAP, ""))
            _contextualRoutingEnabled.value = sp.getBoolean(KEY_CONTEXTUAL_ROUTING_ENABLED, true)
            _promptFavoritesOnWake.value = sp.getBoolean(KEY_PROMPT_FAVORITES_ON_GENERAL_WAKE, false)
            _lowPowerModeEnabled.value = sp.getBoolean(KEY_LOW_POWER_MODE_ENABLED, false)
            _screenOffBatterySaverEnabled.value = sp.getBoolean(KEY_SCREEN_OFF_BATTERY_SAVER_ENABLED, false)
            _offlineQuestQueueingEnabled.value = sp.getBoolean(KEY_OFFLINE_QUEST_QUEUEING_ENABLED, false)
            _quietModeEnabled.value = sp.getBoolean(KEY_QUIET_MODE_ENABLED, false)
            val savedWakePhrase = sp.getString(KEY_CUSTOM_WAKE_WORD_PHRASE, null)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: DEFAULT_CUSTOM_WAKE_WORD_PHRASE
            _customWakeWordPhrase.value = savedWakePhrase
            val savedTargetChatId = sp.getLong(KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_ID, -1L).takeIf { it > 0L }
            _customWakeWordTargetChatId.value = savedTargetChatId
            _customWakeWordTargetChatTitle.value = sp.getString(KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_TITLE, null)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            val savedWakeSensitivity = sp.getFloat(
                KEY_CUSTOM_WAKE_WORD_SENSITIVITY,
                DEFAULT_CUSTOM_WAKE_WORD_SENSITIVITY
            ).coerceIn(0.50f, 0.98f)
            _customWakeWordSensitivity.value = savedWakeSensitivity
            _lastBackupExportTimestampMs.value = sp.getLong(KEY_LAST_BACKUP_EXPORT_MS, 0L)
            val parsedCategoryMap = parseCategoryMap(sp.getString(KEY_CHAT_CATEGORY_MAP, ""))
            _chatCategoryMap.value = parsedCategoryMap
            _messageCategoryMap.value = parseCategoryMap(sp.getString(KEY_MESSAGE_CATEGORY_MAP, ""))
            _chatTagsMap.value = parseTagsMap(sp.getString(KEY_CHAT_TAGS_MAP, ""))
            _chatPriorityMap.value = parsePriorityMap(sp.getString(KEY_CHAT_PRIORITY_MAP, ""))
            _activeLocationProfile.value = ContextLocationProfile.fromName(
                sp.getString(KEY_ACTIVE_LOCATION_PROFILE, ContextLocationProfile.AUTO_DETECT.name)
            )
            _contextTriggerRules.value = parseContextTriggerRules(sp.getString(KEY_CONTEXT_TRIGGER_RULES, ""))
            _chatImportanceOrderMap.value = parseIntMap(sp.getString(KEY_CHAT_IMPORTANCE_ORDER_MAP, ""))
            _chatAvatarMap.value = parseCategoryMap(sp.getString(KEY_CHAT_AVATAR_MAP, ""))
            _chatInitialPromptMap.value = parseCategoryMap(sp.getString(KEY_CHAT_INITIAL_PROMPT_MAP, ""))
            _wakeWordActionMap.value = parseWakeWordActionMap(sp.getString(KEY_WAKE_WORD_ACTION_MAP, ""))
            _categoryWakeWordMap.value = parseStringKeyValueMap(sp.getString(KEY_CATEGORY_WAKE_WORD_MAP, ""))
            _isStealthMode.value = sp.getBoolean(KEY_ADVENTURE_STEALTH_MODE, false)
            _pinnedFriendUids.value = parseStringSetCsv(sp.getString(KEY_PINNED_FRIEND_UIDS, ""))
            val rawStoredTier = sp.getString(KEY_GEMINI_MODEL_TIER, null)
            val isLegacyRetired = rawStoredTier != null && (
                rawStoredTier.contains("1.5", ignoreCase = true) ||
                rawStoredTier.contains("2.5", ignoreCase = true) ||
                rawStoredTier.equals("gemini-1.5-flash", ignoreCase = true) ||
                rawStoredTier.equals("gemini-1.5-pro", ignoreCase = true) ||
                rawStoredTier.equals("gemini-2.5-flash", ignoreCase = true)
            )
            val savedModelTier = if (isLegacyRetired) {
                sp.edit().putString(KEY_GEMINI_MODEL_TIER, GeminiModelTier.STANDARD.name).apply()
                GeminiModelTier.STANDARD
            } else {
                GeminiModelTier.fromNameOrLabel(rawStoredTier ?: GeminiModelTier.STANDARD.name)
            }
            _geminiModelTier.value = savedModelTier
            val savedProcessingMode = GeminiProcessingMode.fromName(
                sp.getString(KEY_GEMINI_PROCESSING_MODE, GeminiProcessingMode.ONLINE.name)
            )
            _geminiProcessingMode.value = savedProcessingMode
            com.example.ai.GeminiRepository.onProcessingModeUpdated(savedProcessingMode)
            _useGoogleSearch.value = sp.getBoolean(KEY_USE_GOOGLE_SEARCH, false)
            _useGoogleMaps.value = sp.getBoolean(KEY_USE_GOOGLE_MAPS, false)
            _assistantVoiceEnabled.value = sp.getBoolean(KEY_ASSISTANT_VOICE_ENABLED, true)
            _assistantVoiceVolume.value = sp.getFloat(KEY_ASSISTANT_VOICE_VOLUME, 1.0f)
            com.example.voice.AudioStateMediator.setBaseTtsOutputVolume(
                volume = _assistantVoiceVolume.value,
                source = "settings_init"
            )
            _userTurnBufferLimit.value = sp.getInt(KEY_USER_TURN_BUFFER_LIMIT, DEFAULT_USER_TURN_BUFFER_LIMIT)
                .coerceIn(1, MAX_CONFIGURABLE_BUFFER_TURNS)
            _maxBufferTurnsState.value = sp.getInt(KEY_MAX_BUFFER_TURNS, DEFAULT_MAX_BUFFER_TURNS)
                .coerceIn(MIN_CONFIGURABLE_BUFFER_TURNS, MAX_CONFIGURABLE_BUFFER_TURNS)
            _pinnedMessageIds.value = parseFavoriteIds(sp.getString(KEY_PINNED_MESSAGE_IDS, ""))
            _wakeWordSensitivityThresholdState.value = sp.getFloat(
                KEY_WAKE_WORD_SENSITIVITY_THRESHOLD,
                DEFAULT_WAKE_WORD_SENSITIVITY_THRESHOLD
            ).coerceIn(MIN_WAKE_WORD_SENSITIVITY_THRESHOLD, MAX_WAKE_WORD_SENSITIVITY_THRESHOLD)
            _wakeWordEnvironmentPresetState.value = WakeWordEnvironmentPreset.fromName(
                sp.getString(KEY_WAKE_WORD_ENVIRONMENT_PRESET, WakeWordEnvironmentPreset.RELAXED_FAR_FIELD.name)
            )
            val storedAmbientOffset = sp.getFloat(
                KEY_AMBIENT_NOISE_FLOOR_OFFSET_DB,
                DEFAULT_AMBIENT_NOISE_FLOOR_OFFSET_DB
            ).coerceIn(MIN_AMBIENT_NOISE_FLOOR_OFFSET_DB, MAX_AMBIENT_NOISE_FLOOR_OFFSET_DB)
            val manualVadEnabled = if (sp.contains(KEY_MANUAL_VAD_OFFSET_ENABLED)) {
                sp.getBoolean(KEY_MANUAL_VAD_OFFSET_ENABLED, DEFAULT_MANUAL_VAD_OFFSET_ENABLED)
            } else {
                storedAmbientOffset > 0f
            }
            val manualVadTargetDb = if (sp.contains(KEY_MANUAL_VAD_OFFSET_TARGET_DB)) {
                sp.getFloat(KEY_MANUAL_VAD_OFFSET_TARGET_DB, DEFAULT_MANUAL_VAD_OFFSET_TARGET_DB)
            } else if (storedAmbientOffset > 0f) {
                storedAmbientOffset
            } else {
                DEFAULT_MANUAL_VAD_OFFSET_TARGET_DB
            }.coerceIn(MIN_AMBIENT_NOISE_FLOOR_OFFSET_DB, MAX_AMBIENT_NOISE_FLOOR_OFFSET_DB)
            _manualVadOffsetEnabledState.value = manualVadEnabled
            _manualVadOffsetTargetDbState.value = manualVadTargetDb
            _ambientNoiseFloorOffsetDbState.value = if (manualVadEnabled) storedAmbientOffset else 0f
            _customWakeAliasesState.value = parseCustomWakeAliases(sp.getString(KEY_CUSTOM_WAKE_ALIASES, ""))
            _dictationSilenceThresholdSecState.value = sp.getInt(
                KEY_DICTATION_SILENCE_THRESHOLD_SEC,
                DEFAULT_DICTATION_SILENCE_THRESHOLD_SEC
            ).coerceIn(MIN_DICTATION_SILENCE_THRESHOLD_SEC, MAX_DICTATION_SILENCE_THRESHOLD_SEC)
            _autoSendAfterManualMicDictationState.value = sp.getBoolean(
                KEY_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION,
                DEFAULT_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION
            )
            _customDictationPatternAdaptationState.value = sp.getBoolean(
                KEY_CUSTOM_DICTATION_PATTERN_ADAPTATION_ENABLED,
                DEFAULT_CUSTOM_DICTATION_PATTERN_ADAPTATION_ENABLED
            )
            _chatResponseDazzlerEnabled.value = sp.getBoolean(
                KEY_CHAT_RESPONSE_DAZZLER_ENABLED,
                DEFAULT_CHAT_RESPONSE_DAZZLER_ENABLED
            )
            _appColorPaletteState.value = com.example.ui.theme.AppColorPalette.fromName(
                sp.getString(
                    KEY_APP_COLOR_PALETTE,
                    com.example.ui.theme.AppColorPalette.HUNTER_GREEN_YELLOW_BLUE.name
                )
            )
            val savedThemeName = sp.getString(KEY_APP_THEME_MODE, null)
                ?: (context.applicationContext ?: context)
                    .getSharedPreferences("gemini_wake_prefs", Context.MODE_PRIVATE)
                    .getString("app_theme", com.example.ui.theme.AppTheme.SYSTEM.name)
            _globalAppThemeState.value = runCatching {
                com.example.ui.theme.AppTheme.valueOf(savedThemeName ?: com.example.ui.theme.AppTheme.SYSTEM.name)
            }.getOrDefault(com.example.ui.theme.AppTheme.SYSTEM)
            _hasRequestedRecordAudioBeforeState.value = sp.getBoolean(
                KEY_HAS_REQUESTED_RECORD_AUDIO_BEFORE,
                false
            )
            _chatResponseDazzlerIntensity.value = DazzlerWaveIntensity.fromName(
                sp.getString(KEY_CHAT_RESPONSE_DAZZLER_INTENSITY, DazzlerWaveIntensity.SUBTLE.name)
            )
            _chatResponseDazzlerHapticEnabled.value = sp.getBoolean(
                KEY_CHAT_RESPONSE_DAZZLER_HAPTIC_ENABLED,
                DEFAULT_CHAT_RESPONSE_DAZZLER_HAPTIC_ENABLED
            )
            _voiceResponseDelayMs.value = sp.getLong(
                KEY_VOICE_RESPONSE_DELAY_MS,
                DEFAULT_VOICE_RESPONSE_DELAY_MS
            ).coerceIn(MIN_VOICE_RESPONSE_DELAY_MS, MAX_VOICE_RESPONSE_DELAY_MS)
            _silentDebugOverlayEnabled.value = sp.getBoolean(
                KEY_SILENT_DEBUG_OVERLAY_ENABLED,
                DEFAULT_SILENT_DEBUG_OVERLAY_ENABLED
            )
            _silentDebugHudNormX.value = sp.getFloat(
                KEY_SILENT_DEBUG_HUD_NORM_X,
                DEFAULT_SILENT_DEBUG_HUD_NORM_X
            ).coerceIn(0f, 1f)
            _silentDebugHudNormY.value = sp.getFloat(
                KEY_SILENT_DEBUG_HUD_NORM_Y,
                DEFAULT_SILENT_DEBUG_HUD_NORM_Y
            ).coerceIn(0f, 1f)
            _handsFreePillNormX.value = sp.getFloat(
                KEY_HANDS_FREE_PILL_NORM_X,
                DEFAULT_HANDS_FREE_PILL_NORM_X
            ).coerceIn(0f, 1f)
            _handsFreePillNormY.value = sp.getFloat(
                KEY_HANDS_FREE_PILL_NORM_Y,
                DEFAULT_HANDS_FREE_PILL_NORM_Y
            ).coerceIn(0f, 1f)
            _syncStatusPillNormX.value = sp.getFloat(
                KEY_SYNC_STATUS_PILL_NORM_X,
                DEFAULT_SYNC_STATUS_PILL_NORM_X
            ).coerceIn(0f, 1f)
            _syncStatusPillNormY.value = sp.getFloat(
                KEY_SYNC_STATUS_PILL_NORM_Y,
                DEFAULT_SYNC_STATUS_PILL_NORM_Y
            ).coerceIn(0f, 1f)
            _wsBridgePillNormX.value = sp.getFloat(
                KEY_WS_BRIDGE_PILL_NORM_X,
                DEFAULT_WS_BRIDGE_PILL_NORM_X
            ).coerceIn(0f, 1f)
            _wsBridgePillNormY.value = sp.getFloat(
                KEY_WS_BRIDGE_PILL_NORM_Y,
                DEFAULT_WS_BRIDGE_PILL_NORM_Y
            ).coerceIn(0f, 1f)
            _preferBuiltInMic.value = sp.getBoolean(
                KEY_PREFER_BUILT_IN_MIC,
                DEFAULT_PREFER_BUILT_IN_MIC
            )
            _selectedTtsEngine.value = sp.getString(
                KEY_SELECTED_TTS_ENGINE,
                DEFAULT_SELECTED_TTS_ENGINE
            )?.trim().orEmpty().ifBlank { DEFAULT_SELECTED_TTS_ENGINE }
            _selectedTtsVoiceName.value = sp.getString(
                KEY_SELECTED_TTS_VOICE_NAME,
                DEFAULT_SELECTED_TTS_VOICE_NAME
            )?.trim().orEmpty()
            _wakeWordDetectedHapticEnabled.value = sp.getBoolean(
                KEY_WAKE_WORD_DETECTED_HAPTIC_ENABLED,
                DEFAULT_WAKE_WORD_DETECTED_HAPTIC_ENABLED
            )
            _ttsEngineSwitchHapticEnabled.value = sp.getBoolean(
                KEY_TTS_ENGINE_SWITCH_HAPTIC_ENABLED,
                DEFAULT_TTS_ENGINE_SWITCH_HAPTIC_ENABLED
            )
            _selectedOrionVoicePersona.value = sp.getString(
                KEY_SELECTED_ORION_VOICE_PERSONA,
                DEFAULT_SELECTED_ORION_VOICE_PERSONA
            )?.trim().orEmpty().ifBlank { DEFAULT_SELECTED_ORION_VOICE_PERSONA }
            _ttsSentimentHapticEnabled.value = sp.getBoolean(
                KEY_TTS_SENTIMENT_HAPTIC_ENABLED,
                DEFAULT_TTS_SENTIMENT_HAPTIC_ENABLED
            )
            _ttsSentimentHapticScale.value = sp.getFloat(
                KEY_TTS_SENTIMENT_HAPTIC_SCALE,
                DEFAULT_TTS_SENTIMENT_HAPTIC_SCALE
            ).coerceIn(0.25f, 1.50f)
            _ttsSpeechRate.value = sp.getFloat(
                KEY_TTS_SPEECH_RATE,
                DEFAULT_TTS_SPEECH_RATE
            ).let { if (it.isNaN()) DEFAULT_TTS_SPEECH_RATE else it.coerceIn(MIN_TTS_SPEECH_RATE, MAX_TTS_SPEECH_RATE) }
            _ttsSpeechPitch.value = sp.getFloat(
                KEY_TTS_SPEECH_PITCH,
                DEFAULT_TTS_SPEECH_PITCH
            ).let { if (it.isNaN()) DEFAULT_TTS_SPEECH_PITCH else it.coerceIn(MIN_TTS_SPEECH_PITCH, MAX_TTS_SPEECH_PITCH) }
            _downloadedTtsVoicePacks.value = sp.getString(
                KEY_DOWNLOADED_TTS_VOICE_PACKS,
                ""
            ).orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            _offlineVoiceSynthesisModeEnabled.value = sp.getBoolean(
                KEY_OFFLINE_VOICE_SYNTHESIS_MODE,
                DEFAULT_OFFLINE_VOICE_SYNTHESIS_MODE
            )
            _wakeWordStarterPromptMap.value = parseStringKeyValueMap(
                sp.getString(KEY_WAKE_WORD_STARTER_PROMPT_MAP, "")
            )
            _wakeWordNewChatTitleMap.value = parseStringKeyValueMap(
                sp.getString(KEY_WAKE_WORD_NEW_CHAT_TITLE_MAP, "")
            )
            _keywordDictionaryRules.value = com.example.voice.KeywordDictionaryEngine.rulesFromJson(
                sp.getString(KEY_KEYWORD_DICTIONARY_RULES, null)
            ).filter { !it.isDeleted }
            _keywordDictionaryTombstones.value = runCatching {
                val raw = sp.getString(KEY_KEYWORD_DICTIONARY_TOMBSTONES, null)
                if (raw.isNullOrBlank()) emptyMap()
                else org.json.JSONObject(raw).let { obj ->
                    buildMap {
                        val keys = obj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            put(k, obj.optLong(k, 0L))
                        }
                    }
                }
            }.getOrDefault(emptyMap())
            val savedSamplingMode = AdaptiveSamplingMode.fromName(
                sp.getString(KEY_ADAPTIVE_SAMPLING_MODE, AdaptiveSamplingMode.BALANCED_ADAPTIVE.name)
            )
            _adaptiveSamplingModeState.value = savedSamplingMode
            val savedAdaptiveSensitivity = sp.getFloat(
                KEY_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD,
                DEFAULT_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD
            ).coerceIn(
                MIN_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD,
                MAX_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD
            )
            _adaptiveBackgroundSensitivityThresholdState.value = savedAdaptiveSensitivity
            val savedSmartBatterySaver = sp.getBoolean(
                KEY_SMART_BATTERY_SAVER_ENABLED,
                DEFAULT_SMART_BATTERY_SAVER_ENABLED
            )
            _smartBatterySaverEnabledState.value = savedSmartBatterySaver
            val savedAggressiveSampling = sp.getBoolean(
                KEY_AGGRESSIVE_BACKGROUND_SAMPLING_ENABLED,
                DEFAULT_AGGRESSIVE_BACKGROUND_SAMPLING_ENABLED
            )
            _aggressiveBackgroundSamplingEnabledState.value = savedAggressiveSampling
            val savedAdaptivePaused = sp.getBoolean(
                KEY_ADAPTIVE_BACKGROUND_SAMPLING_PAUSED,
                DEFAULT_ADAPTIVE_BACKGROUND_SAMPLING_PAUSED
            )
            _adaptiveBackgroundSamplingPausedState.value = savedAdaptivePaused
            _sixHourBatteryAlertThresholdPctState.value = sp.getFloat(
                KEY_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT,
                DEFAULT_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT
            ).coerceIn(
                MIN_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT,
                MAX_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT
            )
            _dailyBatteryDrainThresholdPctState.value = sp.getFloat(
                KEY_DAILY_BATTERY_DRAIN_THRESHOLD_PCT,
                DEFAULT_DAILY_BATTERY_DRAIN_THRESHOLD_PCT
            ).coerceIn(
                MIN_DAILY_BATTERY_DRAIN_THRESHOLD_PCT,
                MAX_DAILY_BATTERY_DRAIN_THRESHOLD_PCT
            )
            _softPowerThresholdNotificationEnabledState.value = sp.getBoolean(
                KEY_SOFT_POWER_THRESHOLD_NOTIFICATION_ENABLED,
                DEFAULT_SOFT_POWER_THRESHOLD_NOTIFICATION_ENABLED
            )
            _softPowerNotificationThresholdPctState.value = sp.getFloat(
                KEY_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT,
                DEFAULT_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT
            ).coerceIn(
                MIN_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT,
                MAX_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT
            )
            com.example.voice.WakeWordVoiceService.setAdaptiveSamplingMode(savedSamplingMode, context)
            com.example.voice.WakeWordVoiceService.setAdaptiveBackgroundSensitivityThreshold(savedAdaptiveSensitivity, context)
            com.example.voice.WakeWordVoiceService.setAggressiveBackgroundSamplingEnabled(savedAggressiveSampling, context)
            com.example.voice.WakeWordVoiceService.setAdaptiveBackgroundSamplingPaused(savedAdaptivePaused, context)
            _listeningWaveformThemeState.value = ListeningWaveformTheme.fromName(
                sp.getString(KEY_LISTENING_WAVEFORM_THEME, ListeningWaveformTheme.HARMONIC_BARS.name)
            )
            _postWakeListeningTimeoutSecState.value = clampPostWakeListeningTimeoutSec(
                sp.getInt(KEY_POST_WAKE_LISTENING_TIMEOUT_SEC, DEFAULT_POST_WAKE_LISTENING_TIMEOUT_SEC)
            )
            _proximityGestureMuteEnabledState.value = sp.getBoolean(
                KEY_PROXIMITY_GESTURE_MUTE_ENABLED,
                DEFAULT_PROXIMITY_GESTURE_MUTE_ENABLED
            )
            _assistantSpeakingHapticEnabled.value = sp.getBoolean(
                KEY_ASSISTANT_SPEAKING_HAPTIC_ENABLED,
                DEFAULT_ASSISTANT_SPEAKING_HAPTIC_ENABLED
            )
            _hasCompletedVoiceGestureTutorial.value = sp.getBoolean(
                KEY_HAS_COMPLETED_VOICE_GESTURE_TUTORIAL,
                DEFAULT_HAS_COMPLETED_VOICE_GESTURE_TUTORIAL
            )
            _backgroundSyncThrottleEnabled.value = sp.getBoolean(
                KEY_BACKGROUND_SYNC_THROTTLE_ENABLED,
                DEFAULT_BACKGROUND_SYNC_THROTTLE_ENABLED
            )
            _backgroundSyncBatteryThresholdPct.value = sp.getInt(
                KEY_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT,
                DEFAULT_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT
            ).coerceIn(
                MIN_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT,
                MAX_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT
            )
            _manualLowBatterySyncOverride.value = sp.getBoolean(
                KEY_MANUAL_LOW_BATTERY_SYNC_OVERRIDE,
                DEFAULT_MANUAL_LOW_BATTERY_SYNC_OVERRIDE
            )
            _downloadedOfflineSttPacks.value = sp.getString(
                KEY_DOWNLOADED_OFFLINE_STT_PACKS,
                ""
            ).orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            _downloadedOfflineTtsLanguagePacks.value = sp.getString(
                KEY_DOWNLOADED_OFFLINE_TTS_LANG_PACKS,
                ""
            ).orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            _geminiNanoVoiceLanguageTag.value = sp.getString(
                KEY_GEMINI_NANO_VOICE_LANGUAGE_TAG,
                DEFAULT_GEMINI_NANO_VOICE_LANGUAGE_TAG
            )?.trim()?.ifBlank { DEFAULT_GEMINI_NANO_VOICE_LANGUAGE_TAG } ?: DEFAULT_GEMINI_NANO_VOICE_LANGUAGE_TAG
            _adaptiveSyncEnabled.value = sp.getBoolean(
                KEY_ADAPTIVE_SYNC_ENABLED,
                DEFAULT_ADAPTIVE_SYNC_ENABLED
            )
            _adaptiveSyncAutoResetErrorEnabled.value = sp.getBoolean(
                KEY_ADAPTIVE_SYNC_AUTO_RESET_ERROR,
                DEFAULT_ADAPTIVE_SYNC_AUTO_RESET_ERROR
            )
            _autoResetOverrideOnLowBatteryEnabled.value = sp.getBoolean(
                KEY_AUTO_RESET_OVERRIDE_ON_LOW_BATTERY,
                DEFAULT_AUTO_RESET_OVERRIDE_ON_LOW_BATTERY
            )
            _ttsVolumeBoostEnabled.value = sp.getBoolean(
                KEY_TTS_VOLUME_BOOST_ENABLED,
                DEFAULT_TTS_VOLUME_BOOST_ENABLED
            )
            _backgroundChargingFlushEnabled.value = sp.getBoolean(
                KEY_BACKGROUND_CHARGING_FLUSH_ENABLED,
                DEFAULT_BACKGROUND_CHARGING_FLUSH_ENABLED
            )
            _backgroundChargingFlushWifiOnly.value = sp.getBoolean(
                KEY_BACKGROUND_CHARGING_FLUSH_WIFI_ONLY,
                DEFAULT_BACKGROUND_CHARGING_FLUSH_WIFI_ONLY
            )
            _adaptiveSyncResetPillEnabled.value = sp.getBoolean(
                KEY_ADAPTIVE_SYNC_RESET_PILL_ENABLED,
                DEFAULT_ADAPTIVE_SYNC_RESET_PILL_ENABLED
            )
            _adaptiveSyncResetPillNormX.value = sp.getFloat(
                KEY_ADAPTIVE_SYNC_RESET_PILL_NORM_X,
                DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X
            ).let { if (it.isNaN()) DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X else it.coerceIn(0f, 1f) }
            _adaptiveSyncResetPillNormY.value = sp.getFloat(
                KEY_ADAPTIVE_SYNC_RESET_PILL_NORM_Y,
                DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y
            ).let { if (it.isNaN()) DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y else it.coerceIn(0f, 1f) }
            com.example.voice.AudioStateMediator.setTtsVolumeBoostEnabled(
                enabled = _ttsVolumeBoostEnabled.value,
                source = "settings_init"
            )
            val savedStartupLock = sp.getBoolean(KEY_REQUIRE_STARTUP_LOCK, false)
            val savedVaultLock = sp.getBoolean(KEY_REQUIRE_VAULT_LOCK, false)
            _requireStartupLock.value = savedStartupLock
            _requireVaultLock.value = savedVaultLock
            com.example.security.VaultSessionManager.initializeBootPosture(
                requireStartupLock = savedStartupLock,
                requireVaultLock = savedVaultLock
            )
            _nexusOverlayMode.value = sp.getString(KEY_NEXUS_OVERLAY_MODE, DEFAULT_NEXUS_OVERLAY_MODE)
                ?.takeIf { it.isNotBlank() } ?: DEFAULT_NEXUS_OVERLAY_MODE
            _nexusWindowNormX.value = sp.getFloat(KEY_NEXUS_WINDOW_NORM_X, 0.04f).coerceIn(0f, 0.95f)
            _nexusWindowNormY.value = sp.getFloat(KEY_NEXUS_WINDOW_NORM_Y, 0.14f).coerceIn(0f, 0.90f)
            _nexusTabVisible.value = sp.getBoolean(KEY_NEXUS_TAB_VISIBLE, DEFAULT_NEXUS_TAB_VISIBLE)
            _nexusEdgeTabNormY.value = sp.getFloat(KEY_NEXUS_EDGE_TAB_NORM_Y, DEFAULT_NEXUS_EDGE_TAB_NORM_Y).coerceIn(0f, 1f)
            _categoriesEdgeTabNormY.value = sp.getFloat(KEY_CATEGORIES_EDGE_TAB_NORM_Y, DEFAULT_CATEGORIES_EDGE_TAB_NORM_Y).coerceIn(0f, 1f)
            _nexusQuickBarVisible.value = sp.getBoolean(KEY_NEXUS_QUICK_BAR_VISIBLE, DEFAULT_NEXUS_QUICK_BAR_VISIBLE)
            _nexusQuickBarCollapsed.value = sp.getBoolean(KEY_NEXUS_QUICK_BAR_COLLAPSED, DEFAULT_NEXUS_QUICK_BAR_COLLAPSED)
            _chatTextSizeMode.value = ChatTextSizeMode.fromNameOrLabel(sp.getString(KEY_CHAT_TEXT_SIZE_MODE, ChatTextSizeMode.COMPACT.name))
            _chatLastReadMap.value = parseTimestampMap(sp.getString(KEY_CHAT_LAST_READ_MAP, ""))
            _syncThreadLastReadMap.value = parseStringTimestampMap(sp.getString(KEY_SYNC_THREAD_LAST_READ_MAP, ""))
            _chatProfileTabVisible.value = sp.getBoolean(KEY_CHAT_PROFILE_TAB_VISIBLE, DEFAULT_CHAT_PROFILE_TAB_VISIBLE)
            _chatProfileTabPinned.value = sp.getBoolean(KEY_CHAT_PROFILE_TAB_PINNED, DEFAULT_CHAT_PROFILE_TAB_PINNED)
            _chatProfileAutoHideEnabled.value = sp.getBoolean(KEY_CHAT_PROFILE_AUTO_HIDE_ENABLED, DEFAULT_CHAT_PROFILE_AUTO_HIDE_ENABLED)
            _notificationDeliveryMode.value = NotificationDeliveryMode.fromName(
                sp.getString(KEY_NOTIFICATION_DELIVERY_MODE, NotificationDeliveryMode.AUDIBLE.name)
            )
            _crashlyticsCollectionEnabled.value = sp.getBoolean(
                KEY_CRASHLYTICS_COLLECTION_ENABLED,
                DEFAULT_CRASHLYTICS_COLLECTION_ENABLED
            )
            _crashlyticsVerboseVoiceLogsEnabled.value = sp.getBoolean(
                KEY_CRASHLYTICS_VERBOSE_VOICE_LOGS_ENABLED,
                DEFAULT_CRASHLYTICS_VERBOSE_VOICE_LOGS_ENABLED
            )
            if (sp.contains(KEY_LOCAL_STUDIO_STORAGE_LIMIT_MB)) {
                _localStudioStorageLimitMbState.value = sp.getLong(
                    KEY_LOCAL_STUDIO_STORAGE_LIMIT_MB,
                    DEFAULT_LOCAL_STUDIO_STORAGE_LIMIT_MB
                ).coerceAtLeast(1L)
            }
            if (sp.contains(KEY_STUDIO_DRIVE_UPLOAD_WIFI_ONLY)) {
                _studioDriveUploadWifiOnlyState.value = sp.getBoolean(
                    KEY_STUDIO_DRIVE_UPLOAD_WIFI_ONLY,
                    DEFAULT_STUDIO_DRIVE_UPLOAD_WIFI_ONLY
                )
            }
            if (sp.contains(KEY_STUDIO_LIFECYCLE_LOGGING_ENABLED)) {
                _studioLifecycleLoggingEnabledState.value = sp.getBoolean(
                    KEY_STUDIO_LIFECYCLE_LOGGING_ENABLED,
                    DEFAULT_STUDIO_LIFECYCLE_LOGGING_ENABLED
                )
            }
            com.example.bridge.ChromeSyncWorker.loadSavedNetworkMode(context)
            com.example.ai.GeminiRepository.onModelTierUpdated(savedModelTier)
            val customCats = parseCustomCategories(sp.getString(KEY_CUSTOM_CATEGORIES_CSV, ""))
            _availableCategories.value = (DEFAULT_CHAT_CATEGORIES + customCats + parsedCategoryMap.values)
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase() }
            isInitialized = true
        }
    }

    private fun parseFavoriteIds(csv: String?): Set<Long> {
        if (csv.isNullOrBlank()) return emptySet()
        return csv.split(",")
            .mapNotNull { it.trim().toLongOrNull() }
            .filter { it > 0L }
            .toSet()
    }

    private fun parseTimestampMap(serialized: String?): Map<Long, Long> {
        if (serialized.isNullOrBlank()) return emptyMap()
        val result = mutableMapOf<Long, Long>()
        serialized.split(";;").forEach { entry ->
            val parts = entry.split("::", limit = 2)
            if (parts.size == 2) {
                val id = parts[0].trim().toLongOrNull()
                val ts = parts[1].trim().toLongOrNull()
                if (id != null && id > 0L && ts != null && ts > 0L) {
                    result[id] = ts
                }
            }
        }
        return result
    }

    private fun serializeTimestampMap(map: Map<Long, Long>): String {
        return map.entries
            .filter { it.key > 0L && it.value > 0L }
            .joinToString(";;") { "${it.key}::${it.value}" }
    }

    private fun parseStringTimestampMap(serialized: String?): Map<String, Long> {
        if (serialized.isNullOrBlank()) return emptyMap()
        val result = mutableMapOf<String, Long>()
        serialized.split(";;").forEach { entry ->
            val parts = entry.split("::", limit = 2)
            if (parts.size == 2) {
                val key = parts[0].trim()
                val ts = parts[1].trim().toLongOrNull()
                if (key.isNotBlank() && ts != null && ts > 0L) {
                    result[key] = ts
                }
            }
        }
        return result
    }

    private fun serializeStringTimestampMap(map: Map<String, Long>): String {
        return map.entries
            .filter { it.key.isNotBlank() && it.value > 0L }
            .joinToString(";;") { "${it.key.replace(";;", "_").replace("::", "_").trim()}::${it.value}" }
    }

    private fun parseCategoryMap(serialized: String?): Map<Long, String> {
        if (serialized.isNullOrBlank()) return emptyMap()
        val result = mutableMapOf<Long, String>()
        serialized.split(";;").forEach { entry ->
            val parts = entry.split("::", limit = 2)
            if (parts.size == 2) {
                val id = parts[0].trim().toLongOrNull()
                val category = parts[1].trim()
                if (id != null && id > 0L && category.isNotBlank()) {
                    result[id] = category
                }
            }
        }
        return result
    }

    private fun serializeCategoryMap(map: Map<Long, String>): String {
        return map.entries
            .filter { it.key > 0L && it.value.isNotBlank() }
            .joinToString(";;") { "${it.key}::${it.value.replace(";;", " ").replace("::", " ").trim()}" }
    }

    private fun parseTagsMap(serialized: String?): Map<Long, Set<String>> {
        if (serialized.isNullOrBlank()) return emptyMap()
        val result = mutableMapOf<Long, Set<String>>()
        serialized.split(";;").forEach { entry ->
            val parts = entry.split("::", limit = 2)
            if (parts.size == 2) {
                val id = parts[0].trim().toLongOrNull()
                val tags = parts[1].split("|")
                    .map { it.trim().removePrefix("#").trim() }
                    .filter { it.isNotBlank() }
                    .toSet()
                if (id != null && id > 0L && tags.isNotEmpty()) {
                    result[id] = tags
                }
            }
        }
        return result
    }

    private fun serializeTagsMap(map: Map<Long, Set<String>>): String {
        return map.entries
            .filter { it.key > 0L && it.value.isNotEmpty() }
            .joinToString(";;") { (id, tags) ->
                val cleanTags = tags.map { it.replace("|", "").replace(";;", "").replace("::", "").trim() }
                    .filter { it.isNotBlank() }
                "$id::${cleanTags.joinToString("|")}"
            }
    }

    private fun parseCustomCategories(csv: String?): List<String> {
        if (csv.isNullOrBlank()) return emptyList()
        return csv.split("|")
            .map { it.trim() }
            .filter { it.isNotBlank() }
    }

    fun getChatCategory(context: Context, chatId: Long): String? {
        ensureInitialized(context)
        return _chatCategoryMap.value[chatId]
    }

    fun setChatCategory(context: Context, chatId: Long, category: String?) {
        if (chatId <= 0L) return
        ensureInitialized(context)
        val cleanCategory = category?.trim()?.takeIf { it.isNotBlank() }
        val updated = _chatCategoryMap.value.toMutableMap().apply {
            if (cleanCategory == null) remove(chatId) else put(chatId, cleanCategory)
        }.toMap()
        _chatCategoryMap.value = updated
        if (cleanCategory != null) {
            addCustomCategory(context, cleanCategory)
        }
        prefs(context).edit()
            .putString(KEY_CHAT_CATEGORY_MAP, serializeCategoryMap(updated))
            .apply()
    }

    /**
     * Automatically applies the conversation session's pre-assigned category to a message in that session.
     */
    fun applyCategoryToMessage(
        context: Context,
        messageId: Long,
        chatId: Long,
        explicitCategory: String? = null
    ): String? {
        if (messageId <= 0L && chatId <= 0L) return null
        ensureInitialized(context)
        val resolvedCategory = explicitCategory?.trim()?.takeIf { it.isNotBlank() }
            ?: _chatCategoryMap.value[chatId]?.trim()?.takeIf { it.isNotBlank() }
            ?: return null
        if (messageId > 0L) {
            val updatedMsgMap = _messageCategoryMap.value.toMutableMap().apply {
                put(messageId, resolvedCategory)
            }.toMap()
            _messageCategoryMap.value = updatedMsgMap
            prefs(context).edit()
                .putString(KEY_MESSAGE_CATEGORY_MAP, serializeCategoryMap(updatedMsgMap))
                .apply()
        }
        return resolvedCategory
    }

    /**
     * Updates the category for a chat session and propagates it to all message IDs belonging to that session.
     */
    fun applyCategoryToChatAndMessages(
        context: Context,
        chatId: Long,
        category: String?,
        messageIds: Collection<Long> = emptyList()
    ) {
        if (chatId <= 0L) return
        setChatCategory(context, chatId, category)
        val cleanCat = category?.trim()?.takeIf { it.isNotBlank() }
        if (messageIds.isNotEmpty()) {
            val updatedMsgMap = _messageCategoryMap.value.toMutableMap()
            for (msgId in messageIds) {
                if (msgId > 0L) {
                    if (cleanCat == null) updatedMsgMap.remove(msgId) else updatedMsgMap[msgId] = cleanCat
                }
            }
            val finalMap = updatedMsgMap.toMap()
            _messageCategoryMap.value = finalMap
            prefs(context).edit()
                .putString(KEY_MESSAGE_CATEGORY_MAP, serializeCategoryMap(finalMap))
                .apply()
        }
    }

    fun getEffectiveMessageCategory(messageId: Long, chatId: Long): String? {
        return _messageCategoryMap.value[messageId] ?: _chatCategoryMap.value[chatId]
    }

    fun addCustomCategory(context: Context, category: String) {
        val clean = category.trim()
        if (clean.isBlank()) return
        ensureInitialized(context)
        val merged = (_availableCategories.value + clean)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }
        _availableCategories.value = merged
        val customOnly = merged.filter { cat ->
            DEFAULT_CHAT_CATEGORIES.none { it.equals(cat, ignoreCase = true) }
        }
        prefs(context).edit()
            .putString(KEY_CUSTOM_CATEGORIES_CSV, customOnly.joinToString("|"))
            .apply()
    }

    fun getChatTags(context: Context, chatId: Long): Set<String> {
        ensureInitialized(context)
        return _chatTagsMap.value[chatId] ?: emptySet()
    }

    fun setChatTags(context: Context, chatId: Long, tags: Set<String>) {
        if (chatId <= 0L) return
        ensureInitialized(context)
        val cleanTags = tags.map { it.trim().removePrefix("#").trim() }
            .filter { it.isNotBlank() }
            .toSet()
        val updated = _chatTagsMap.value.toMutableMap().apply {
            if (cleanTags.isEmpty()) remove(chatId) else put(chatId, cleanTags)
        }.toMap()
        _chatTagsMap.value = updated
        prefs(context).edit()
            .putString(KEY_CHAT_TAGS_MAP, serializeTagsMap(updated))
            .apply()
    }

    fun toggleChatTag(context: Context, chatId: Long, tag: String): Set<String> {
        ensureInitialized(context)
        val normalized = tag.trim().removePrefix("#").trim()
        if (normalized.isBlank()) return getChatTags(context, chatId)
        val current = getChatTags(context, chatId).toMutableSet()
        val existingMatch = current.firstOrNull { it.equals(normalized, ignoreCase = true) }
        if (existingMatch != null) {
            current.remove(existingMatch)
        } else {
            current.add(normalized)
        }
        setChatTags(context, chatId, current)
        return current
    }

    fun isFavoriteChat(context: Context, chatId: Long): Boolean {
        ensureInitialized(context)
        return _favoriteChatIds.value.contains(chatId)
    }

    fun toggleFavoriteChat(context: Context, chatId: Long): Set<Long> {
        ensureInitialized(context)
        val updated = _favoriteChatIds.value.toMutableSet().apply {
            if (contains(chatId)) remove(chatId) else add(chatId)
        }.toSet()
        _favoriteChatIds.value = updated
        prefs(context).edit()
            .putString(KEY_FAVORITE_CHAT_IDS, updated.joinToString(","))
            .apply()
        return updated
    }

    fun setFavoriteChats(context: Context, chatIds: Set<Long>) {
        ensureInitialized(context)
        val cleaned = chatIds.filter { it > 0L }.toSet()
        _favoriteChatIds.value = cleaned
        prefs(context).edit()
            .putString(KEY_FAVORITE_CHAT_IDS, cleaned.joinToString(","))
            .apply()
    }

    fun isPinnedChat(context: Context, chatId: Long): Boolean {
        ensureInitialized(context)
        return _pinnedChatIds.value.contains(chatId)
    }

    /**
     * Toggles whether [chatId] is pinned to the top of the chat list regardless of recency.
     * Returns the updated set of pinned chat IDs.
     */
    fun togglePinnedChat(context: Context, chatId: Long, nowMs: Long = System.currentTimeMillis()): Set<Long> {
        if (chatId <= 0L) return _pinnedChatIds.value
        ensureInitialized(context)
        val updatedTimestamps = _pinnedTimestampsMap.value.toMutableMap()
        val updatedPinned = _pinnedChatIds.value.toMutableSet().apply {
            if (contains(chatId)) {
                remove(chatId)
                updatedTimestamps.remove(chatId)
            } else {
                add(chatId)
                updatedTimestamps[chatId] = nowMs
            }
        }.toSet()
        val finalTimestamps = updatedTimestamps.toMap()
        _pinnedChatIds.value = updatedPinned
        _pinnedTimestampsMap.value = finalTimestamps
        prefs(context).edit()
            .putString(KEY_PINNED_CHAT_IDS, updatedPinned.joinToString(","))
            .putString(KEY_PINNED_TIMESTAMPS_MAP, serializeTimestampMap(finalTimestamps))
            .apply()
        return updatedPinned
    }

    fun unpinChat(context: Context, chatId: Long) {
        if (chatId <= 0L) return
        ensureInitialized(context)
        if (!_pinnedChatIds.value.contains(chatId)) return
        val updatedPinned = (_pinnedChatIds.value - chatId)
        val updatedTimestamps = (_pinnedTimestampsMap.value - chatId)
        _pinnedChatIds.value = updatedPinned
        _pinnedTimestampsMap.value = updatedTimestamps
        prefs(context).edit()
            .putString(KEY_PINNED_CHAT_IDS, updatedPinned.joinToString(","))
            .putString(KEY_PINNED_TIMESTAMPS_MAP, serializeTimestampMap(updatedTimestamps))
            .apply()
    }

    /**
     * Orders [chats] so that all pinned chats appear at the top of the list regardless of recency,
     * followed by unpinned chats ordered by recency (`lastUpdatedAt` descending).
     */
    fun sortChatsWithPinnedFirst(
        chats: List<com.example.data.model.ChatSession>,
        pinnedIds: Set<Long> = _pinnedChatIds.value,
        pinnedTimestamps: Map<Long, Long> = _pinnedTimestampsMap.value
    ): List<com.example.data.model.ChatSession> {
        if (chats.size <= 1) return chats
        return chats.sortedWith(
            Comparator { a, b ->
                val aPinned = a.isPinned || pinnedIds.contains(a.id)
                val bPinned = b.isPinned || pinnedIds.contains(b.id)
                when {
                    aPinned && !bPinned -> -1
                    !aPinned && bPinned -> 1
                    aPinned && bPinned -> {
                        val aPinTime = pinnedTimestamps[a.id] ?: 0L
                        val bPinTime = pinnedTimestamps[b.id] ?: 0L
                        if (aPinTime != bPinTime && aPinTime > 0L && bPinTime > 0L) {
                            bPinTime.compareTo(aPinTime)
                        } else {
                            b.lastUpdatedAt.compareTo(a.lastUpdatedAt)
                        }
                    }
                    else -> b.lastUpdatedAt.compareTo(a.lastUpdatedAt)
                }
            }
        )
    }

    fun setContextualRoutingEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _contextualRoutingEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_CONTEXTUAL_ROUTING_ENABLED, enabled).apply()
    }

    fun setPromptFavoritesOnWake(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _promptFavoritesOnWake.value = enabled
        prefs(context).edit().putBoolean(KEY_PROMPT_FAVORITES_ON_GENERAL_WAKE, enabled).apply()
    }

    /**
     * Records a successful JSON or CSV backup export timestamp so the 30-day backup reminder
     * resets its countdown window.
     */
    fun recordBackupExportTimestamp(
        context: Context,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        ensureInitialized(context)
        _lastBackupExportTimestampMs.value = timestampMs
        prefs(context).edit()
            .putLong(KEY_LAST_BACKUP_EXPORT_MS, timestampMs)
            .apply()
    }

    fun getLastBackupExportTimestamp(context: Context): Long {
        ensureInitialized(context)
        return prefs(context).getLong(KEY_LAST_BACKUP_EXPORT_MS, 0L)
    }

    /**
     * Returns true if the user has not exported a backup in over [thresholdDays] (default 30 days).
     * Uses the earliest known chat creation timestamp or first install timestamp when no export
     * has ever been performed yet.
     */
    fun isBackupOverdue(
        context: Context,
        earliestChatCreatedAtMs: Long? = null,
        nowMs: Long = System.currentTimeMillis(),
        thresholdDays: Long = BACKUP_REMINDER_THRESHOLD_DAYS
    ): Boolean {
        ensureInitialized(context)
        val sp = prefs(context)
        val lastExportMs = sp.getLong(KEY_LAST_BACKUP_EXPORT_MS, 0L)
        val referenceMs = when {
            lastExportMs > 0L -> lastExportMs
            earliestChatCreatedAtMs != null && earliestChatCreatedAtMs > 0L -> earliestChatCreatedAtMs
            else -> sp.getLong(KEY_FIRST_INSTALL_TIMESTAMP_MS, nowMs)
        }
        val thresholdMs = thresholdDays * 24L * 60L * 60L * 1000L
        return (nowMs - referenceMs) >= thresholdMs
    }

    fun daysSinceLastBackup(
        context: Context,
        earliestChatCreatedAtMs: Long? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        ensureInitialized(context)
        val sp = prefs(context)
        val lastExportMs = sp.getLong(KEY_LAST_BACKUP_EXPORT_MS, 0L)
        val referenceMs = when {
            lastExportMs > 0L -> lastExportMs
            earliestChatCreatedAtMs != null && earliestChatCreatedAtMs > 0L -> earliestChatCreatedAtMs
            else -> sp.getLong(KEY_FIRST_INSTALL_TIMESTAMP_MS, nowMs)
        }
        return ((nowMs - referenceMs).coerceAtLeast(0L)) / (24L * 60L * 60L * 1000L)
    }

    /**
     * Pillar 3 — System Hygiene:
     * Stops the loopback relay socket (`LocalSyncRelayServer` and `ChromeBridgeSocketManager`),
     * clears the in-memory audio & message hot buffers, and flushes ephemeral cache files
     * (`exports/`, staged camera/screenshot files, and optional disk message cache buffers)
     * **without** wiping any Room database tables.
     */
    fun forceResetAndClear(
        context: Context,
        relayServer: LocalSyncRelayServer? = null,
        bufferManager: ChatMemoryBufferManager? = null,
        clearAudioBufferCallback: (() -> Unit)? = null,
        preserveDiskCache: Boolean = false
    ): HygieneResetResult {
        ensureInitialized(context)

        // 1. Stop LocalSyncRelayServer (127.0.0.1:8765) and clear deduplication cache
        var relayStopped = false
        try {
            if (relayServer != null) {
                relayServer.stop()
                relayServer.clearTurnDeduplicationCache()
                relayStopped = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping LocalSyncRelayServer during forceResetAndClear", e)
        }

        // 2. Force reset ChromeBridgeSocketManager
        val newBridgePort = try {
            ChromeBridgeSocketManager.forceResetAndClear(
                context = context.applicationContext,
                preserveDiskCache = preserveDiskCache
            )
        } catch (e: Exception) {
            Log.w(TAG, "Error resetting ChromeBridgeSocketManager", e)
            -1
        }

        // 3. Clear active PCM/voice audio buffer
        var audioCleared = false
        try {
            clearAudioBufferCallback?.invoke()
            audioCleared = true
        } catch (e: Exception) {
            Log.w(TAG, "Error clearing audio buffer during forceResetAndClear", e)
        }

        // 4. Detach in-memory hot window in ChatMemoryBufferManager
        var memoryDetached = false
        try {
            bufferManager?.detachChat()
            memoryDetached = true
        } catch (e: Exception) {
            Log.w(TAG, "Error detaching ChatMemoryBufferManager", e)
        }

        // 5. Flush ephemeral cache files in cacheDir without touching Room SQLite database files
        val flushedCount = flushEphemeralCacheFiles(
            cacheDir = context.applicationContext.cacheDir,
            preserveChatDiskBuffers = preserveDiskCache
        )

        val result = HygieneResetResult(
            relayServerStopped = relayStopped,
            bridgeSocketPortReset = newBridgePort,
            audioBufferCleared = audioCleared,
            memoryBufferDetached = memoryDetached,
            flushedCacheFilesCount = flushedCount,
            roomTablesPreserved = true
        )
        _lastHygieneResetResult.value = result
        _lastHygieneResetMessage.value = result.summaryMessage
        Log.i(
            TAG,
            "forceResetAndClear complete: relayStopped=$relayStopped, flushedFiles=$flushedCount, roomTablesPreserved=true"
        )
        return result
    }

    /**
     * Deletes temporary export files (`cacheDir/exports`), staged camera/screenshot files,
     * and (unless [preserveChatDiskBuffers] is true) temporary disk message buffers.
     * Never touches the application's Room database directory.
     */
    fun flushEphemeralCacheFiles(
        cacheDir: File,
        preserveChatDiskBuffers: Boolean = false
    ): Int {
        if (!cacheDir.exists() || !cacheDir.isDirectory) return 0
        var deletedCount = 0

        // Flush cacheDir/exports
        val exportsDir = File(cacheDir, "exports")
        if (exportsDir.exists() && exportsDir.isDirectory) {
            exportsDir.listFiles()?.forEach { file ->
                try {
                    if (file.isFile && file.delete()) {
                        deletedCount++
                    }
                } catch (_: Throwable) {
                }
            }
        }

        // Flush cacheDir/chat_disk_buffers if not preserving across sessions
        if (!preserveChatDiskBuffers) {
            val diskBuffersDir = File(cacheDir, "chat_disk_buffers")
            if (diskBuffersDir.exists() && diskBuffersDir.isDirectory) {
                diskBuffersDir.listFiles()?.forEach { file ->
                    try {
                        if (file.isFile && file.delete()) {
                            deletedCount++
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
        }

        // Flush top-level ephemeral staged files (staged_camera_*, temp_*, screenshot_*)
        cacheDir.listFiles()?.forEach { file ->
            try {
                if (file.isFile && (
                        file.name.startsWith("staged_camera_") ||
                            file.name.startsWith("temp_") ||
                            file.name.startsWith("shared_") ||
                            file.name.endsWith(".tmp")
                        )
                ) {
                    if (file.delete()) {
                        deletedCount++
                    }
                }
            } catch (_: Throwable) {
            }
        }

        return deletedCount
    }

    /**
     * Enables or disables Low Power Mode, which stops the constant background wake-word
     * listener while keeping the UI microphone button functional to extend battery life on older devices.
     */
    fun setLowPowerModeEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        prefs(context).edit().putBoolean(KEY_LOW_POWER_MODE_ENABLED, enabled).apply()
        _lowPowerModeEnabled.value = enabled
    }

    fun isLowPowerModeEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _lowPowerModeEnabled.value
    }

    /**
     * Enables or disables Screen-Off Battery Saver mode, which reduces the wake word detection
     * polling frequency (from 60ms to 450ms) when the device screen is off.
     */
    fun setScreenOffBatterySaverEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        prefs(context).edit().putBoolean(KEY_SCREEN_OFF_BATTERY_SAVER_ENABLED, enabled).apply()
        _screenOffBatterySaverEnabled.value = enabled
        com.example.voice.WakeWordVoiceService.setScreenOffBatterySaverEnabled(enabled, context)
    }

    fun isScreenOffBatterySaverEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _screenOffBatterySaverEnabled.value
    }

    fun setAdaptiveSamplingMode(context: Context, mode: AdaptiveSamplingMode) {
        ensureInitialized(context)
        _adaptiveSamplingModeState.value = mode
        prefs(context).edit().putString(KEY_ADAPTIVE_SAMPLING_MODE, mode.name).apply()
        com.example.voice.WakeWordVoiceService.setAdaptiveSamplingMode(mode, context)
    }

    fun setAdaptiveBackgroundSensitivityThreshold(context: Context, threshold: Float): Float {
        ensureInitialized(context)
        val clamped = threshold.coerceIn(
            MIN_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD,
            MAX_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD
        )
        _adaptiveBackgroundSensitivityThresholdState.value = clamped
        prefs(context).edit().putFloat(KEY_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD, clamped).apply()
        com.example.voice.WakeWordVoiceService.setAdaptiveBackgroundSensitivityThreshold(clamped, context)
        return clamped
    }

    fun getAdaptiveBackgroundSensitivityThreshold(context: Context): Float {
        ensureInitialized(context)
        return _adaptiveBackgroundSensitivityThresholdState.value
    }

    fun setSmartBatterySaverEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _smartBatterySaverEnabledState.value = enabled
        prefs(context).edit().putBoolean(KEY_SMART_BATTERY_SAVER_ENABLED, enabled).apply()
        runCatching {
            com.example.voice.BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        }
    }

    fun isSmartBatterySaverEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _smartBatterySaverEnabledState.value
    }

    fun setAggressiveBackgroundSamplingEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _aggressiveBackgroundSamplingEnabledState.value = enabled
        prefs(context).edit().putBoolean(KEY_AGGRESSIVE_BACKGROUND_SAMPLING_ENABLED, enabled).apply()
        com.example.voice.WakeWordVoiceService.setAggressiveBackgroundSamplingEnabled(enabled, context)
    }

    fun isAggressiveBackgroundSamplingEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _aggressiveBackgroundSamplingEnabledState.value
    }

    fun setAdaptiveBackgroundSamplingPaused(context: Context, paused: Boolean) {
        ensureInitialized(context)
        _adaptiveBackgroundSamplingPausedState.value = paused
        prefs(context).edit().putBoolean(KEY_ADAPTIVE_BACKGROUND_SAMPLING_PAUSED, paused).apply()
        com.example.voice.WakeWordVoiceService.setAdaptiveBackgroundSamplingPaused(paused, context)
    }

    fun isAdaptiveBackgroundSamplingPaused(context: Context): Boolean {
        ensureInitialized(context)
        return _adaptiveBackgroundSamplingPausedState.value
    }

    fun setSixHourBatteryAlertThresholdPct(context: Context, thresholdPct: Float): Float {
        ensureInitialized(context)
        val clamped = thresholdPct.coerceIn(
            MIN_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT,
            MAX_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT
        )
        _sixHourBatteryAlertThresholdPctState.value = clamped
        prefs(context).edit().putFloat(KEY_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT, clamped).apply()
        return clamped
    }

    fun getSixHourBatteryAlertThresholdPct(context: Context): Float {
        ensureInitialized(context)
        return _sixHourBatteryAlertThresholdPctState.value
    }

    fun setDailyBatteryDrainThresholdPct(context: Context, thresholdPct: Float): Float {
        ensureInitialized(context)
        val clamped = thresholdPct.coerceIn(
            MIN_DAILY_BATTERY_DRAIN_THRESHOLD_PCT,
            MAX_DAILY_BATTERY_DRAIN_THRESHOLD_PCT
        )
        _dailyBatteryDrainThresholdPctState.value = clamped
        prefs(context).edit().putFloat(KEY_DAILY_BATTERY_DRAIN_THRESHOLD_PCT, clamped).apply()
        return clamped
    }

    fun getDailyBatteryDrainThresholdPct(context: Context): Float {
        ensureInitialized(context)
        return _dailyBatteryDrainThresholdPctState.value
    }

    fun setSoftPowerThresholdNotificationEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _softPowerThresholdNotificationEnabledState.value = enabled
        prefs(context).edit().putBoolean(KEY_SOFT_POWER_THRESHOLD_NOTIFICATION_ENABLED, enabled).apply()
    }

    fun isSoftPowerThresholdNotificationEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _softPowerThresholdNotificationEnabledState.value
    }

    fun setSoftPowerNotificationThresholdPct(context: Context, thresholdPct: Float): Float {
        ensureInitialized(context)
        val clamped = thresholdPct.coerceIn(
            MIN_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT,
            MAX_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT
        )
        _softPowerNotificationThresholdPctState.value = clamped
        prefs(context).edit().putFloat(KEY_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT, clamped).apply()
        return clamped
    }

    fun getSoftPowerNotificationThresholdPct(context: Context): Float {
        ensureInitialized(context)
        return _softPowerNotificationThresholdPctState.value
    }

    fun setListeningWaveformTheme(context: Context, theme: ListeningWaveformTheme) {
        ensureInitialized(context)
        _listeningWaveformThemeState.value = theme
        prefs(context).edit().putString(KEY_LISTENING_WAVEFORM_THEME, theme.name).apply()
    }

    fun clampPostWakeListeningTimeoutSec(seconds: Int): Int {
        return seconds.coerceIn(
            MIN_POST_WAKE_LISTENING_TIMEOUT_SEC,
            MAX_POST_WAKE_LISTENING_TIMEOUT_SEC
        )
    }

    fun getPostWakeListeningTimeoutSec(context: Context): Int {
        ensureInitialized(context)
        return _postWakeListeningTimeoutSecState.value
    }

    fun getPostWakeListeningTimeoutMs(context: Context): Long {
        return getPostWakeListeningTimeoutSec(context) * 1000L
    }

    fun setPostWakeListeningTimeoutSec(context: Context, seconds: Int): Int {
        ensureInitialized(context)
        val clamped = clampPostWakeListeningTimeoutSec(seconds)
        _postWakeListeningTimeoutSecState.value = clamped
        prefs(context).edit().putInt(KEY_POST_WAKE_LISTENING_TIMEOUT_SEC, clamped).apply()
        return clamped
    }

    fun isProximityGestureMuteEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _proximityGestureMuteEnabledState.value
    }

    fun setProximityGestureMuteEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _proximityGestureMuteEnabledState.value = enabled
        prefs(context).edit().putBoolean(KEY_PROXIMITY_GESTURE_MUTE_ENABLED, enabled).apply()
    }

    fun isAssistantSpeakingHapticEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _assistantSpeakingHapticEnabled.value
    }

    fun setAssistantSpeakingHapticEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _assistantSpeakingHapticEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_ASSISTANT_SPEAKING_HAPTIC_ENABLED, enabled).apply()
    }

    fun hasCompletedVoiceGestureTutorial(context: Context): Boolean {
        ensureInitialized(context)
        return _hasCompletedVoiceGestureTutorial.value
    }

    fun setVoiceGestureTutorialCompleted(context: Context, completed: Boolean) {
        ensureInitialized(context)
        _hasCompletedVoiceGestureTutorial.value = completed
        prefs(context).edit().putBoolean(KEY_HAS_COMPLETED_VOICE_GESTURE_TUTORIAL, completed).apply()
    }

    fun isBackgroundSyncThrottleEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _backgroundSyncThrottleEnabled.value
    }

    fun setBackgroundSyncThrottleEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _backgroundSyncThrottleEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_BACKGROUND_SYNC_THROTTLE_ENABLED, enabled).apply()
    }

    fun getBackgroundSyncBatteryThresholdPct(context: Context): Int {
        ensureInitialized(context)
        return _backgroundSyncBatteryThresholdPct.value
    }

    fun setBackgroundSyncBatteryThresholdPct(context: Context, thresholdPct: Int): Int {
        ensureInitialized(context)
        val clamped = thresholdPct.coerceIn(
            MIN_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT,
            MAX_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT
        )
        _backgroundSyncBatteryThresholdPct.value = clamped
        prefs(context).edit().putInt(KEY_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT, clamped).apply()
        return clamped
    }

    fun isManualLowBatterySyncOverrideEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _manualLowBatterySyncOverride.value
    }

    fun setManualLowBatterySyncOverride(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _manualLowBatterySyncOverride.value = enabled
        prefs(context).edit().putBoolean(KEY_MANUAL_LOW_BATTERY_SYNC_OVERRIDE, enabled).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[MANUAL_LOW_BATTERY_SYNC_OVERRIDE_PREF] = enabled
                }
            }
        }
    }

    fun isAdaptiveSyncEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _adaptiveSyncEnabled.value
    }

    fun setAdaptiveSyncEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _adaptiveSyncEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_ADAPTIVE_SYNC_ENABLED, enabled).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[ADAPTIVE_SYNC_ENABLED_PREF] = enabled
                }
            }
        }
    }

    fun isAdaptiveSyncAutoResetErrorEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _adaptiveSyncAutoResetErrorEnabled.value
    }

    fun setAdaptiveSyncAutoResetErrorEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _adaptiveSyncAutoResetErrorEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_ADAPTIVE_SYNC_AUTO_RESET_ERROR, enabled).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[ADAPTIVE_SYNC_AUTO_RESET_ERROR_PREF] = enabled
                }
            }
        }
    }

    fun isBackgroundChargingFlushEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _backgroundChargingFlushEnabled.value
    }

    fun setBackgroundChargingFlushEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _backgroundChargingFlushEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_BACKGROUND_CHARGING_FLUSH_ENABLED, enabled).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[BACKGROUND_CHARGING_FLUSH_ENABLED_PREF] = enabled
                }
            }
        }
    }

    fun isBackgroundChargingFlushWifiOnly(context: Context): Boolean {
        ensureInitialized(context)
        return _backgroundChargingFlushWifiOnly.value
    }

    fun setBackgroundChargingFlushWifiOnly(context: Context, wifiOnly: Boolean) {
        ensureInitialized(context)
        _backgroundChargingFlushWifiOnly.value = wifiOnly
        prefs(context).edit().putBoolean(KEY_BACKGROUND_CHARGING_FLUSH_WIFI_ONLY, wifiOnly).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[BACKGROUND_CHARGING_FLUSH_WIFI_ONLY_PREF] = wifiOnly
                }
            }
        }
    }

    fun isAutoResetOverrideOnLowBatteryEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _autoResetOverrideOnLowBatteryEnabled.value
    }

    fun setAutoResetOverrideOnLowBatteryEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _autoResetOverrideOnLowBatteryEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_AUTO_RESET_OVERRIDE_ON_LOW_BATTERY, enabled).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[AUTO_RESET_OVERRIDE_ON_LOW_BATTERY_PREF] = enabled
                }
            }
        }
    }

    fun isAdaptiveSyncResetPillEnabled(context: Context): Boolean {
        ensureInitialized(context)
        val enabled = prefs(context).getBoolean(
            KEY_ADAPTIVE_SYNC_RESET_PILL_ENABLED,
            DEFAULT_ADAPTIVE_SYNC_RESET_PILL_ENABLED
        )
        _adaptiveSyncResetPillEnabled.value = enabled
        return enabled
    }

    fun setAdaptiveSyncResetPillEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _adaptiveSyncResetPillEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_ADAPTIVE_SYNC_RESET_PILL_ENABLED, enabled).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[ADAPTIVE_SYNC_RESET_PILL_ENABLED_PREF] = enabled
                }
            }
        }
    }

    fun getAdaptiveSyncResetPillNormalizedOffset(context: Context): Pair<Float, Float> {
        ensureInitialized(context)
        val sp = prefs(context)
        val x = sp.getFloat(KEY_ADAPTIVE_SYNC_RESET_PILL_NORM_X, DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X)
            .let { if (it.isNaN()) DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X else it.coerceIn(0f, 1f) }
        val y = sp.getFloat(KEY_ADAPTIVE_SYNC_RESET_PILL_NORM_Y, DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y)
            .let { if (it.isNaN()) DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y else it.coerceIn(0f, 1f) }
        _adaptiveSyncResetPillNormX.value = x
        _adaptiveSyncResetPillNormY.value = y
        return x to y
    }

    fun setAdaptiveSyncResetPillNormalizedOffset(context: Context, normX: Float, normY: Float) {
        ensureInitialized(context)
        val clampedX = if (normX.isNaN()) DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X else normX.coerceIn(0f, 1f)
        val clampedY = if (normY.isNaN()) DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y else normY.coerceIn(0f, 1f)
        _adaptiveSyncResetPillNormX.value = clampedX
        _adaptiveSyncResetPillNormY.value = clampedY
        prefs(context).edit()
            .putFloat(KEY_ADAPTIVE_SYNC_RESET_PILL_NORM_X, clampedX)
            .putFloat(KEY_ADAPTIVE_SYNC_RESET_PILL_NORM_Y, clampedY)
            .apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[ADAPTIVE_SYNC_RESET_PILL_NORM_X_PREF] = clampedX
                    preferences[ADAPTIVE_SYNC_RESET_PILL_NORM_Y_PREF] = clampedY
                }
            }
        }
    }

    fun resetAdaptiveSyncResetPillNormalizedOffset(context: Context) {
        setAdaptiveSyncResetPillNormalizedOffset(
            context = context,
            normX = DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X,
            normY = DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y
        )
    }

    fun isTtsVolumeBoostEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _ttsVolumeBoostEnabled.value
    }

    fun setTtsVolumeBoostEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _ttsVolumeBoostEnabled.value = enabled
        com.example.voice.AudioStateMediator.setTtsVolumeBoostEnabled(enabled, source = "app_settings_manager")
        prefs(context).edit().putBoolean(KEY_TTS_VOLUME_BOOST_ENABLED, enabled).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[TTS_VOLUME_BOOST_ENABLED_PREF] = enabled
                }
            }
        }
    }

    fun getDownloadedOfflineSttPacks(context: Context): Set<String> {
        ensureInitialized(context)
        val raw = prefs(context).getString(KEY_DOWNLOADED_OFFLINE_STT_PACKS, "").orEmpty()
        val parsed = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        _downloadedOfflineSttPacks.value = parsed
        return parsed
    }

    fun setDownloadedOfflineSttPacks(context: Context, tags: Set<String>) {
        ensureInitialized(context)
        val sanitized = tags.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val serialized = sanitized.sorted().joinToString(",")
        _downloadedOfflineSttPacks.value = sanitized
        prefs(context).edit().putString(KEY_DOWNLOADED_OFFLINE_STT_PACKS, serialized).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[DOWNLOADED_OFFLINE_STT_PACKS_PREF] = serialized
                }
            }
        }
    }

    fun getDownloadedOfflineTtsLanguagePacks(context: Context): Set<String> {
        ensureInitialized(context)
        val raw = prefs(context).getString(KEY_DOWNLOADED_OFFLINE_TTS_LANG_PACKS, "").orEmpty()
        val parsed = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        _downloadedOfflineTtsLanguagePacks.value = parsed
        return parsed
    }

    fun setDownloadedOfflineTtsLanguagePacks(context: Context, tags: Set<String>) {
        ensureInitialized(context)
        val sanitized = tags.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val serialized = sanitized.sorted().joinToString(",")
        _downloadedOfflineTtsLanguagePacks.value = sanitized
        prefs(context).edit().putString(KEY_DOWNLOADED_OFFLINE_TTS_LANG_PACKS, serialized).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[DOWNLOADED_OFFLINE_TTS_LANG_PACKS_PREF] = serialized
                }
            }
        }
    }

    fun getGeminiNanoVoiceLanguageTag(context: Context): String {
        ensureInitialized(context)
        return _geminiNanoVoiceLanguageTag.value
    }

    fun setGeminiNanoVoiceLanguageTag(context: Context, languageTag: String) {
        ensureInitialized(context)
        val clean = languageTag.trim().ifBlank { DEFAULT_GEMINI_NANO_VOICE_LANGUAGE_TAG }
        _geminiNanoVoiceLanguageTag.value = clean
        prefs(context).edit().putString(KEY_GEMINI_NANO_VOICE_LANGUAGE_TAG, clean).apply()
        val appCtx = context.applicationContext ?: context
        settingsIoScope.launch {
            runCatching {
                appCtx.studioSettingsDataStore.edit { preferences ->
                    preferences[GEMINI_NANO_VOICE_LANGUAGE_TAG_PREF] = clean
                }
            }
        }
    }

    /**
     * Enables or disables the global offline Room-backed queueing mechanism (`'Offline Cache'` mode
     * when `true`, `'Online Sync'` mode when `false`).
     */
    fun setOfflineQuestQueueingEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        prefs(context).edit().putBoolean(KEY_OFFLINE_QUEST_QUEUEING_ENABLED, enabled).apply()
        _offlineQuestQueueingEnabled.value = enabled
    }

    fun isOfflineQuestQueueingEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _offlineQuestQueueingEnabled.value
    }

    fun setUseGoogleSearch(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _useGoogleSearch.value = enabled
        prefs(context).edit().putBoolean(KEY_USE_GOOGLE_SEARCH, enabled).apply()
        com.example.ai.GeminiRepository.getInstance().invalidateAndRefreshModelForTier(
            _geminiModelTier.value,
            com.example.ai.GeminiRepository.resolveModelNameForTier(_geminiModelTier.value)
        )
    }

    fun setUseGoogleMaps(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        _useGoogleMaps.value = enabled
        prefs(context).edit().putBoolean(KEY_USE_GOOGLE_MAPS, enabled).apply()
        com.example.ai.GeminiRepository.getInstance().invalidateAndRefreshModelForTier(
            _geminiModelTier.value,
            com.example.ai.GeminiRepository.resolveModelNameForTier(_geminiModelTier.value)
        )
    }

    fun setAssistantVoiceEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        val changed = _assistantVoiceEnabled.value != enabled
        _assistantVoiceEnabled.value = enabled
        prefs(context).edit()
            .putBoolean(KEY_ASSISTANT_VOICE_ENABLED, enabled)
            .putBoolean("auto_speak_enabled", enabled)
            .apply()
        if (changed) {
            LocalSettingsAndVoiceStore.updateAndPersist(context.applicationContext ?: context) { state ->
                state.copy(isTtsEnabled = enabled)
            }
        }
    }

    fun setAssistantVoiceVolume(context: Context, volume: Float) {
        ensureInitialized(context)
        val clamped = volume.coerceIn(0f, 1f)
        _assistantVoiceVolume.value = clamped
        com.example.voice.AudioStateMediator.setBaseTtsOutputVolume(clamped, source = "app_settings_manager")
        prefs(context).edit().putFloat(KEY_ASSISTANT_VOICE_VOLUME, clamped).apply()
    }

    fun setUserTurnBufferLimit(context: Context, limit: Int): Int {
        ensureInitialized(context)
        val clamped = limit.coerceIn(1, MAX_CONFIGURABLE_BUFFER_TURNS)
        _userTurnBufferLimit.value = clamped
        prefs(context).edit().putInt(KEY_USER_TURN_BUFFER_LIMIT, clamped).apply()
        if (clamped >= MIN_CONFIGURABLE_BUFFER_TURNS) {
            _maxBufferTurnsState.value = clamped
            prefs(context).edit().putInt(KEY_MAX_BUFFER_TURNS, clamped).apply()
            val ds = bindStudioDataStore(context)
            settingsIoScope.launch {
                runCatching {
                    ds.edit { preferences ->
                        preferences[MAX_BUFFER_TURNS_PREF] = clamped
                    }
                }
            }
        }
        return clamped
    }

    fun getUserTurnBufferLimit(context: Context): Int {
        ensureInitialized(context)
        val stored = prefs(context)
            .getInt(KEY_USER_TURN_BUFFER_LIMIT, DEFAULT_USER_TURN_BUFFER_LIMIT)
            .coerceIn(1, MAX_CONFIGURABLE_BUFFER_TURNS)
        if (stored != _userTurnBufferLimit.value) {
            _userTurnBufferLimit.value = stored
        }
        return _userTurnBufferLimit.value
    }

    fun getMaxBufferTurns(context: Context? = null): Int {
        if (context != null) {
            ensureInitialized(context)
            val sp = prefs(context)
            if (sp.contains(KEY_MAX_BUFFER_TURNS)) {
                val stored = sp.getInt(KEY_MAX_BUFFER_TURNS, DEFAULT_MAX_BUFFER_TURNS)
                    .coerceIn(MIN_CONFIGURABLE_BUFFER_TURNS, MAX_CONFIGURABLE_BUFFER_TURNS)
                if (stored != _maxBufferTurnsState.value) {
                    _maxBufferTurnsState.value = stored
                }
            }
        }
        return _maxBufferTurnsState.value.coerceIn(MIN_CONFIGURABLE_BUFFER_TURNS, MAX_CONFIGURABLE_BUFFER_TURNS)
    }

    fun setMaxBufferTurns(context: Context, limit: Int): Int {
        ensureInitialized(context)
        val clamped = limit.coerceIn(MIN_CONFIGURABLE_BUFFER_TURNS, MAX_CONFIGURABLE_BUFFER_TURNS)
        _maxBufferTurnsState.value = clamped
        _userTurnBufferLimit.value = clamped
        prefs(context).edit()
            .putInt(KEY_MAX_BUFFER_TURNS, clamped)
            .putInt(KEY_USER_TURN_BUFFER_LIMIT, clamped)
            .apply()
        val ds = bindStudioDataStore(context)
        settingsIoScope.launch {
            runCatching {
                ds.edit { preferences ->
                    preferences[MAX_BUFFER_TURNS_PREF] = clamped
                }
            }
        }
        return clamped
    }

    suspend fun setMaxBufferTurnsAsync(context: Context, limit: Int): Int {
        ensureInitialized(context)
        val clamped = limit.coerceIn(MIN_CONFIGURABLE_BUFFER_TURNS, MAX_CONFIGURABLE_BUFFER_TURNS)
        _maxBufferTurnsState.value = clamped
        _userTurnBufferLimit.value = clamped
        prefs(context).edit()
            .putInt(KEY_MAX_BUFFER_TURNS, clamped)
            .putInt(KEY_USER_TURN_BUFFER_LIMIT, clamped)
            .apply()
        val ds = bindStudioDataStore(context)
        ds.edit { preferences ->
            preferences[MAX_BUFFER_TURNS_PREF] = clamped
        }
        return clamped
    }

    fun isMessagePinned(context: Context? = null, messageId: Long): Boolean {
        if (messageId <= 0L) return false
        if (context != null) {
            ensureInitialized(context)
        }
        return messageId in _pinnedMessageIds.value
    }

    fun getPinnedMessageIds(context: Context? = null): Set<Long> {
        if (context != null) {
            ensureInitialized(context)
        }
        return _pinnedMessageIds.value
    }

    fun setMessagePinned(context: Context, messageId: Long, pinned: Boolean): Boolean {
        if (messageId <= 0L) return false
        ensureInitialized(context)
        val updated = _pinnedMessageIds.value.toMutableSet().apply {
            if (pinned) add(messageId) else remove(messageId)
        }.toSet()
        _pinnedMessageIds.value = updated
        val csv = updated.sorted().joinToString(",")
        prefs(context).edit().putString(KEY_PINNED_MESSAGE_IDS, csv).apply()
        val ds = bindStudioDataStore(context)
        settingsIoScope.launch {
            runCatching {
                ds.edit { preferences ->
                    preferences[PINNED_MESSAGE_IDS_PREF] = csv
                }
            }
        }
        return pinned
    }

    fun togglePinnedMessage(context: Context, messageId: Long): Boolean {
        if (messageId <= 0L) return false
        val next = !isMessagePinned(context, messageId)
        return setMessagePinned(context, messageId, next)
    }

    suspend fun togglePinnedMessageAsync(context: Context, messageId: Long): Boolean {
        if (messageId <= 0L) return false
        ensureInitialized(context)
        val next = messageId !in _pinnedMessageIds.value
        val updated = _pinnedMessageIds.value.toMutableSet().apply {
            if (next) add(messageId) else remove(messageId)
        }.toSet()
        _pinnedMessageIds.value = updated
        val csv = updated.sorted().joinToString(",")
        prefs(context).edit().putString(KEY_PINNED_MESSAGE_IDS, csv).apply()
        val ds = bindStudioDataStore(context)
        ds.edit { preferences ->
            preferences[PINNED_MESSAGE_IDS_PREF] = csv
        }
        return next
    }

    fun clearPinnedMessages(context: Context) {
        ensureInitialized(context)
        _pinnedMessageIds.value = emptySet()
        prefs(context).edit().remove(KEY_PINNED_MESSAGE_IDS).apply()
        val ds = bindStudioDataStore(context)
        settingsIoScope.launch {
            runCatching {
                ds.edit { preferences ->
                    preferences.remove(PINNED_MESSAGE_IDS_PREF)
                }
            }
        }
    }

    internal fun replacePinnedMessageIdsFromStore(context: Context, activeIds: Set<Long>) {
        val normalized = activeIds.filter { it > 0L }.toSet()
        _pinnedMessageIds.value = normalized
        val csv = normalized.sorted().joinToString(",")
        prefs(context).edit().putString(KEY_PINNED_MESSAGE_IDS, csv).apply()
        val ds = bindStudioDataStore(context)
        settingsIoScope.launch {
            runCatching {
                ds.edit { preferences ->
                    if (csv.isBlank()) {
                        preferences.remove(PINNED_MESSAGE_IDS_PREF)
                    } else {
                        preferences[PINNED_MESSAGE_IDS_PREF] = csv
                    }
                }
            }
        }
    }

    fun setRequireStartupLock(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        prefs(context).edit().putBoolean(KEY_REQUIRE_STARTUP_LOCK, enabled).apply()
        _requireStartupLock.value = enabled
        com.example.security.VaultSessionManager.syncLockPosture(
            requireStartupLock = enabled,
            requireVaultLock = _requireVaultLock.value
        )
    }

    fun setRequireVaultLock(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        prefs(context).edit().putBoolean(KEY_REQUIRE_VAULT_LOCK, enabled).apply()
        _requireVaultLock.value = enabled
        if (enabled) {
            com.example.security.VaultSessionManager.lockVaultNow()
        } else {
            com.example.security.VaultSessionManager.syncLockPosture(
                requireStartupLock = _requireStartupLock.value,
                requireVaultLock = false
            )
        }
    }

    fun setNexusOverlayMode(context: Context, mode: String) {
        ensureInitialized(context)
        val clean = mode.trim().ifBlank { DEFAULT_NEXUS_OVERLAY_MODE }
        prefs(context).edit().putString(KEY_NEXUS_OVERLAY_MODE, clean).apply()
        _nexusOverlayMode.value = clean
    }

    fun setNexusWindowNormalizedOffset(context: Context, normX: Float, normY: Float) {
        ensureInitialized(context)
        val safeX = normX.coerceIn(0f, 0.95f)
        val safeY = normY.coerceIn(0f, 0.90f)
        prefs(context).edit()
            .putFloat(KEY_NEXUS_WINDOW_NORM_X, safeX)
            .putFloat(KEY_NEXUS_WINDOW_NORM_Y, safeY)
            .apply()
        _nexusWindowNormX.value = safeX
        _nexusWindowNormY.value = safeY
    }

    fun isNexusTabVisible(context: Context): Boolean {
        ensureInitialized(context)
        val persisted = prefs(context).getBoolean(KEY_NEXUS_TAB_VISIBLE, DEFAULT_NEXUS_TAB_VISIBLE)
        _nexusTabVisible.value = persisted
        return persisted
    }

    fun setNexusTabVisible(context: Context, visible: Boolean) {
        ensureInitialized(context)
        prefs(context).edit().putBoolean(KEY_NEXUS_TAB_VISIBLE, visible).apply()
        _nexusTabVisible.value = visible
    }

    fun toggleNexusTabVisible(context: Context): Boolean {
        val next = !isNexusTabVisible(context)
        setNexusTabVisible(context, next)
        return next
    }

    fun getNexusEdgeTabNormY(context: Context): Float {
        ensureInitialized(context)
        val persisted = prefs(context).getFloat(KEY_NEXUS_EDGE_TAB_NORM_Y, DEFAULT_NEXUS_EDGE_TAB_NORM_Y).coerceIn(0f, 1f)
        _nexusEdgeTabNormY.value = persisted
        return persisted
    }

    fun setNexusEdgeTabNormY(context: Context, normY: Float) {
        ensureInitialized(context)
        val clamped = if (normY.isFinite()) normY.coerceIn(0f, 1f) else DEFAULT_NEXUS_EDGE_TAB_NORM_Y
        _nexusEdgeTabNormY.value = clamped
        prefs(context).edit().putFloat(KEY_NEXUS_EDGE_TAB_NORM_Y, clamped).apply()
    }

    fun resetNexusEdgeTabNormY(context: Context) {
        setNexusEdgeTabNormY(context, DEFAULT_NEXUS_EDGE_TAB_NORM_Y)
    }

    fun getCategoriesEdgeTabNormY(context: Context): Float {
        ensureInitialized(context)
        val persisted = prefs(context).getFloat(KEY_CATEGORIES_EDGE_TAB_NORM_Y, DEFAULT_CATEGORIES_EDGE_TAB_NORM_Y).coerceIn(0f, 1f)
        _categoriesEdgeTabNormY.value = persisted
        return persisted
    }

    fun setCategoriesEdgeTabNormY(context: Context, normY: Float) {
        ensureInitialized(context)
        val clamped = if (normY.isFinite()) normY.coerceIn(0f, 1f) else DEFAULT_CATEGORIES_EDGE_TAB_NORM_Y
        _categoriesEdgeTabNormY.value = clamped
        prefs(context).edit().putFloat(KEY_CATEGORIES_EDGE_TAB_NORM_Y, clamped).apply()
    }

    fun resetCategoriesEdgeTabNormY(context: Context) {
        setCategoriesEdgeTabNormY(context, DEFAULT_CATEGORIES_EDGE_TAB_NORM_Y)
    }

    fun isNexusQuickBarVisible(context: Context): Boolean {
        ensureInitialized(context)
        val persisted = prefs(context).getBoolean(KEY_NEXUS_QUICK_BAR_VISIBLE, DEFAULT_NEXUS_QUICK_BAR_VISIBLE)
        _nexusQuickBarVisible.value = persisted
        return persisted
    }

    fun setNexusQuickBarVisible(context: Context, visible: Boolean) {
        ensureInitialized(context)
        prefs(context).edit().putBoolean(KEY_NEXUS_QUICK_BAR_VISIBLE, visible).apply()
        _nexusQuickBarVisible.value = visible
    }

    fun isNexusQuickBarCollapsed(context: Context): Boolean {
        ensureInitialized(context)
        val persisted = prefs(context).getBoolean(KEY_NEXUS_QUICK_BAR_COLLAPSED, DEFAULT_NEXUS_QUICK_BAR_COLLAPSED)
        _nexusQuickBarCollapsed.value = persisted
        return persisted
    }

    fun setNexusQuickBarCollapsed(context: Context, collapsed: Boolean) {
        ensureInitialized(context)
        prefs(context).edit().putBoolean(KEY_NEXUS_QUICK_BAR_COLLAPSED, collapsed).apply()
        _nexusQuickBarCollapsed.value = collapsed
    }

    fun toggleNexusQuickBarCollapsed(context: Context): Boolean {
        val next = !isNexusQuickBarCollapsed(context)
        setNexusQuickBarCollapsed(context, next)
        return next
    }

    fun getChatTextSizeMode(context: Context? = null): ChatTextSizeMode {
        if (context != null) {
            ensureInitialized(context)
            val raw = prefs(context).getString(KEY_CHAT_TEXT_SIZE_MODE, null)
            if (!raw.isNullOrBlank()) {
                val parsed = ChatTextSizeMode.fromNameOrLabel(raw)
                if (parsed != _chatTextSizeMode.value) {
                    _chatTextSizeMode.value = parsed
                }
            }
        }
        return _chatTextSizeMode.value
    }

    fun setChatTextSizeMode(context: Context?, mode: ChatTextSizeMode): ChatTextSizeMode {
        if (context != null) {
            ensureInitialized(context)
            prefs(context).edit().putString(KEY_CHAT_TEXT_SIZE_MODE, mode.name).apply()
        }
        _chatTextSizeMode.value = mode
        return mode
    }

    fun markChatRead(
        context: Context?,
        chatId: Long,
        timestampMs: Long = System.currentTimeMillis()
    ): Map<Long, Long> {
        if (chatId <= 0L) return _chatLastReadMap.value
        if (context != null) {
            ensureInitialized(context)
        }
        val safeTs = timestampMs.coerceAtLeast(1L)
        val existing = _chatLastReadMap.value[chatId] ?: 0L
        if (safeTs <= existing) return _chatLastReadMap.value
        val updated = _chatLastReadMap.value.toMutableMap().apply {
            put(chatId, safeTs)
        }.toMap()
        _chatLastReadMap.value = updated
        if (context != null) {
            prefs(context).edit()
                .putString(KEY_CHAT_LAST_READ_MAP, serializeTimestampMap(updated))
                .apply()
        }
        return updated
    }

    fun setChatLastReadTimestamp(
        context: Context?,
        chatId: Long,
        timestampMs: Long
    ): Map<Long, Long> {
        if (chatId <= 0L) return _chatLastReadMap.value
        if (context != null) {
            ensureInitialized(context)
        }
        val updated = _chatLastReadMap.value.toMutableMap().apply {
            if (timestampMs <= 0L) remove(chatId) else put(chatId, timestampMs)
        }.toMap()
        _chatLastReadMap.value = updated
        if (context != null) {
            prefs(context).edit()
                .putString(KEY_CHAT_LAST_READ_MAP, serializeTimestampMap(updated))
                .apply()
        }
        return updated
    }

    fun markSyncThreadRead(
        context: Context?,
        threadId: String,
        timestampMs: Long = System.currentTimeMillis()
    ): Map<String, Long> {
        val cleanId = threadId.trim()
        if (cleanId.isBlank()) return _syncThreadLastReadMap.value
        if (context != null) {
            ensureInitialized(context)
        }
        val safeTs = timestampMs.coerceAtLeast(1L)
        val existing = _syncThreadLastReadMap.value[cleanId] ?: 0L
        if (safeTs <= existing) return _syncThreadLastReadMap.value
        val updated = _syncThreadLastReadMap.value.toMutableMap().apply {
            put(cleanId, safeTs)
        }.toMap()
        _syncThreadLastReadMap.value = updated
        if (context != null) {
            prefs(context).edit()
                .putString(KEY_SYNC_THREAD_LAST_READ_MAP, serializeStringTimestampMap(updated))
                .apply()
        }
        return updated
    }

    fun setSyncThreadLastReadTimestamp(
        context: Context?,
        threadId: String,
        timestampMs: Long
    ): Map<String, Long> {
        val cleanId = threadId.trim()
        if (cleanId.isBlank()) return _syncThreadLastReadMap.value
        if (context != null) {
            ensureInitialized(context)
        }
        val updated = _syncThreadLastReadMap.value.toMutableMap().apply {
            if (timestampMs <= 0L) remove(cleanId) else put(cleanId, timestampMs)
        }.toMap()
        _syncThreadLastReadMap.value = updated
        if (context != null) {
            prefs(context).edit()
                .putString(KEY_SYNC_THREAD_LAST_READ_MAP, serializeStringTimestampMap(updated))
                .apply()
        }
        return updated
    }

    fun clearAllReadWatermarks(context: Context? = null) {
        if (context != null) {
            ensureInitialized(context)
            prefs(context).edit()
                .remove(KEY_CHAT_LAST_READ_MAP)
                .remove(KEY_SYNC_THREAD_LAST_READ_MAP)
                .apply()
        }
        _chatLastReadMap.value = emptyMap()
        _syncThreadLastReadMap.value = emptyMap()
    }

    fun isChatProfileTabVisible(context: Context): Boolean {
        ensureInitialized(context)
        val persisted = prefs(context).getBoolean(KEY_CHAT_PROFILE_TAB_VISIBLE, DEFAULT_CHAT_PROFILE_TAB_VISIBLE)
        _chatProfileTabVisible.value = persisted
        return persisted
    }

    fun setChatProfileTabVisible(context: Context, visible: Boolean) {
        ensureInitialized(context)
        prefs(context).edit().putBoolean(KEY_CHAT_PROFILE_TAB_VISIBLE, visible).apply()
        _chatProfileTabVisible.value = visible
    }

    fun isChatProfileTabPinned(context: Context): Boolean {
        ensureInitialized(context)
        val persisted = prefs(context).getBoolean(KEY_CHAT_PROFILE_TAB_PINNED, DEFAULT_CHAT_PROFILE_TAB_PINNED)
        _chatProfileTabPinned.value = persisted
        return persisted
    }

    fun setChatProfileTabPinned(context: Context, pinned: Boolean) {
        ensureInitialized(context)
        prefs(context).edit().putBoolean(KEY_CHAT_PROFILE_TAB_PINNED, pinned).apply()
        _chatProfileTabPinned.value = pinned
    }

    fun isChatProfileAutoHideEnabled(context: Context): Boolean {
        ensureInitialized(context)
        val persisted = prefs(context).getBoolean(KEY_CHAT_PROFILE_AUTO_HIDE_ENABLED, DEFAULT_CHAT_PROFILE_AUTO_HIDE_ENABLED)
        _chatProfileAutoHideEnabled.value = persisted
        return persisted
    }

    fun setChatProfileAutoHideEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        prefs(context).edit().putBoolean(KEY_CHAT_PROFILE_AUTO_HIDE_ENABLED, enabled).apply()
        _chatProfileAutoHideEnabled.value = enabled
    }

    /**
     * Persists a user-defined custom wake word phrase in [SharedPreferences] (`gemini_wake_settings`)
     * and synchronizes it with [com.example.voice.WakeWordVoiceService] so background and foreground
     * speech recognizers immediately listen for the saved phrase.
     */
    fun saveCustomWakeWordPhrase(
        context: Context,
        phrase: String,
        chatId: Long? = null,
        sensitivity: Float = com.example.voice.WakeWordVoiceService.DEFAULT_CUSTOM_WAKE_SENSITIVITY,
        chatTitle: String? = null
    ): String {
        ensureInitialized(context)
        val sanitized = phrase.trim().ifBlank { DEFAULT_CUSTOM_WAKE_WORD_PHRASE }
        val coercedSensitivity = sensitivity.coerceIn(0.50f, 0.98f)
        val validChatId = chatId?.takeIf { it > 0L }
        val cleanTitle = chatTitle?.trim()?.takeIf { it.isNotBlank() }
        val editor = prefs(context).edit()
            .putString(KEY_CUSTOM_WAKE_WORD_PHRASE, sanitized)
            .putFloat(KEY_CUSTOM_WAKE_WORD_SENSITIVITY, coercedSensitivity)
        if (validChatId != null) {
            editor.putLong(KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_ID, validChatId)
            _customWakeWordTargetChatId.value = validChatId
            if (cleanTitle != null) {
                editor.putString(KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_TITLE, cleanTitle)
                _customWakeWordTargetChatTitle.value = cleanTitle
            }
        } else if (chatId == -1L) {
            editor.remove(KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_ID)
            editor.remove(KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_TITLE)
            _customWakeWordTargetChatId.value = null
            _customWakeWordTargetChatTitle.value = null
        }
        editor.apply()
        _customWakeWordPhrase.value = sanitized
        _customWakeWordSensitivity.value = coercedSensitivity
        com.example.voice.WakeWordVoiceService.setCustomWakeWord(
            phrase = sanitized,
            chatId = validChatId ?: _customWakeWordTargetChatId.value,
            sensitivity = coercedSensitivity,
            context = context
        )
        return sanitized
    }

    fun getCustomWakeWordTargetChatId(context: Context): Long? {
        ensureInitialized(context)
        val stored = prefs(context).getLong(KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_ID, -1L).takeIf { it > 0L }
        if (stored != _customWakeWordTargetChatId.value) {
            _customWakeWordTargetChatId.value = stored
        }
        return _customWakeWordTargetChatId.value
    }

    fun getCustomWakeWordTargetChatTitle(context: Context): String? {
        ensureInitialized(context)
        val stored = prefs(context).getString(KEY_CUSTOM_WAKE_WORD_TARGET_CHAT_TITLE, null)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        if (stored != _customWakeWordTargetChatTitle.value) {
            _customWakeWordTargetChatTitle.value = stored
        }
        return _customWakeWordTargetChatTitle.value
    }

    /**
     * Persists the wake word detection sensitivity threshold in [SharedPreferences] and updates
     * [com.example.voice.WakeWordVoiceService].
     */
    fun saveCustomWakeWordSensitivity(context: Context, sensitivity: Float): Float {
        ensureInitialized(context)
        val coerced = sensitivity.coerceIn(0.50f, 0.98f)
        prefs(context).edit()
            .putFloat(KEY_CUSTOM_WAKE_WORD_SENSITIVITY, coerced)
            .apply()
        _customWakeWordSensitivity.value = coerced
        com.example.voice.WakeWordVoiceService.setCustomWakeWord(
            phrase = _customWakeWordPhrase.value,
            chatId = com.example.voice.WakeWordVoiceService.customWakeWordTargetChatId,
            sensitivity = coerced,
            context = context
        )
        return coerced
    }

    /**
     * Reads the currently saved wake word detection sensitivity threshold from [SharedPreferences].
     */
    fun getCustomWakeWordSensitivity(context: Context): Float {
        ensureInitialized(context)
        val stored = prefs(context).getFloat(
            KEY_CUSTOM_WAKE_WORD_SENSITIVITY,
            DEFAULT_CUSTOM_WAKE_WORD_SENSITIVITY
        ).coerceIn(0.50f, 0.98f)
        if (stored != _customWakeWordSensitivity.value) {
            _customWakeWordSensitivity.value = stored
        }
        return _customWakeWordSensitivity.value
    }

    /**
     * Reads the currently saved custom wake word phrase from [SharedPreferences].
     */
    fun getCustomWakeWordPhrase(context: Context): String {
        ensureInitialized(context)
        val stored = prefs(context).getString(KEY_CUSTOM_WAKE_WORD_PHRASE, null)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        if (stored != null && stored != _customWakeWordPhrase.value) {
            _customWakeWordPhrase.value = stored
        }
        return _customWakeWordPhrase.value
    }

    /**
     * Resets the custom wake word phrase in [SharedPreferences] back to [DEFAULT_CUSTOM_WAKE_WORD_PHRASE] ("Hey Gemini").
     */
    fun resetCustomWakeWordPhrase(context: Context): String {
        return saveCustomWakeWordPhrase(context, DEFAULT_CUSTOM_WAKE_WORD_PHRASE, chatId = -1L)
    }

    /**
     * Dynamic battery drain calculation for the Low Power Mode settings menu.
     * Queries Android [android.os.BatteryManager] for live battery percentage, charge counter (uAh),
     * and instantaneous discharge current (`BATTERY_PROPERTY_CURRENT_NOW`), falling back to
     * realistic device profiles when running on a virtualized/test battery.
     */
    fun calculateEstimatedBatteryRemaining(
        context: Context,
        lowPowerModeEnabled: Boolean = _lowPowerModeEnabled.value,
        batteryPercentOverride: Int? = null,
        measuredCurrentMaOverride: Float? = null
    ): BatteryDrainEstimate {
        val appContext = context.applicationContext
        val batteryManager = runCatching {
            appContext.getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
        }.getOrNull()

        val rawPercent = batteryPercentOverride ?: runCatching {
            val prop = batteryManager?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            if (prop in 1..100) {
                prop
            } else {
                val sticky = appContext.registerReceiver(
                    null,
                    android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)
                )
                val level = sticky?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = sticky?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1) ?: -1
                if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else 78
            }
        }.getOrDefault(78).coerceIn(5, 100)

        val chargeCounterUah = runCatching {
            batteryManager?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: -1
        }.getOrDefault(-1)

        val remainingChargeMah = if (chargeCounterUah > 100_000) {
            (chargeCounterUah / 1000f).coerceIn(150f, 6000f)
        } else {
            (DEFAULT_BATTERY_CAPACITY_MAH * (rawPercent / 100f)).coerceAtLeast(150f)
        }

        val rawCurrentNowUa = runCatching {
            batteryManager?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
        }.getOrDefault(0)

        val measuredMa = measuredCurrentMaOverride ?: run {
            val absVal = kotlin.math.abs(rawCurrentNowUa).toFloat()
            val converted = if (absVal > 2500f) absVal / 1000f else absVal
            if (converted in 45f..1600f) converted else 0f
        }

        val lowPowerDrainMa = if (measuredMa > 0f) {
            if (lowPowerModeEnabled) {
                measuredMa.coerceAtLeast(60f)
            } else {
                (measuredMa - WAKE_WORD_LISTENER_OVERHEAD_MA).coerceAtLeast(75f)
            }
        } else {
            BASE_IDLE_APP_DRAIN_MA
        }

        val activeWakeDrainMa = (lowPowerDrainMa + WAKE_WORD_LISTENER_OVERHEAD_MA).coerceAtLeast(lowPowerDrainMa + 25f)
        val effectiveDrainMa = if (lowPowerModeEnabled) lowPowerDrainMa else activeWakeDrainMa

        val hoursWithLowPower = (remainingChargeMah / lowPowerDrainMa).coerceIn(0.4f, 72f)
        val hoursWithWakeActive = (remainingChargeMah / activeWakeDrainMa).coerceIn(0.3f, 65f)
        val estimatedHoursRemaining = if (lowPowerModeEnabled) hoursWithLowPower else hoursWithWakeActive
        val bonusHoursSaved = (hoursWithLowPower - hoursWithWakeActive).coerceAtLeast(0.2f)

        val roundedEst = kotlin.math.round(estimatedHoursRemaining * 10f) / 10f
        val roundedBonus = kotlin.math.round(bonusHoursSaved * 10f) / 10f
        val roundedDrain = kotlin.math.round(effectiveDrainMa).toInt()

        val formattedLabel = if (lowPowerModeEnabled) {
            "Estimated Hours Remaining: ${roundedEst}h (+${roundedBonus}h saved • ~${roundedDrain} mA drain at $rawPercent%)"
        } else {
            "Estimated Hours Remaining: ${roundedEst}h (${roundedEst + roundedBonus}h with Low Power Mode • ~${roundedDrain} mA drain)"
        }

        return BatteryDrainEstimate(
            batteryPercent = rawPercent,
            remainingChargeMah = remainingChargeMah,
            currentDrainMa = effectiveDrainMa,
            activeWakeDrainMa = activeWakeDrainMa,
            lowPowerDrainMa = lowPowerDrainMa,
            estimatedHoursRemaining = roundedEst,
            bonusHoursSaved = roundedBonus,
            lowPowerModeEnabled = lowPowerModeEnabled,
            formattedLabel = formattedLabel
        )
    }

    private fun parsePriorityMap(raw: String?): Map<Long, ChatPriorityLevel> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = mutableMapOf<Long, ChatPriorityLevel>()
        raw.split(";").forEach { entry ->
            val parts = entry.split("=", limit = 2)
            if (parts.size == 2) {
                val id = parts[0].trim().toLongOrNull()
                if (id != null && id > 0L) {
                    result[id] = ChatPriorityLevel.fromName(parts[1].trim())
                }
            }
        }
        return result
    }

    private fun serializePriorityMap(map: Map<Long, ChatPriorityLevel>): String {
        return map.entries.joinToString(";") { "${it.key}=${it.value.name}" }
    }

    fun getChatPriorityLevel(context: Context, chatId: Long): ChatPriorityLevel {
        ensureInitialized(context)
        return _chatPriorityMap.value[chatId] ?: ChatPriorityLevel.NORMAL
    }

    fun setChatPriorityLevel(
        context: Context,
        chatId: Long,
        priority: ChatPriorityLevel
    ): Map<Long, ChatPriorityLevel> {
        ensureInitialized(context)
        if (chatId <= 0L) return _chatPriorityMap.value
        val updated = _chatPriorityMap.value.toMutableMap().apply {
            put(chatId, priority)
        }.toMap()
        _chatPriorityMap.value = updated
        prefs(context).edit()
            .putString(KEY_CHAT_PRIORITY_MAP, serializePriorityMap(updated))
            .apply()
        return updated
    }

    fun setActiveLocationProfile(
        context: Context,
        profile: ContextLocationProfile
    ): ContextLocationProfile {
        ensureInitialized(context)
        _activeLocationProfile.value = profile
        prefs(context).edit()
            .putString(KEY_ACTIVE_LOCATION_PROFILE, profile.name)
            .apply()
        return profile
    }

    /**
     * Resolves the user's current contextual place/location profile by checking:
     * 1. Explicit user-selected [activeLocationProfile] if not [ContextLocationProfile.AUTO_DETECT].
     * 2. Coarse location via Android `LocationManager.NETWORK_PROVIDER` when `ACCESS_COARSE_LOCATION` is granted.
     * 3. Smart schedule/time-of-day fallback (`WORK` during workday business hours, `LEARNING` in late afternoon,
     *    `HOME` in the evening/weekend).
     */
    fun resolveCurrentLocationContext(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ): ResolvedLocationContext {
        ensureInitialized(context)
        val explicitProfile = _activeLocationProfile.value
        val hasCoarsePermission = androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

        var coarseLatLonLabel: String? = null
        if (hasCoarsePermission) {
            runCatching {
                val locManager = context.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
                val lastLoc = locManager?.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
                    ?: locManager?.getLastKnownLocation(android.location.LocationManager.PASSIVE_PROVIDER)
                if (lastLoc != null) {
                    val latRounded = kotlin.math.round(lastLoc.latitude * 100.0) / 100.0
                    val lonRounded = kotlin.math.round(lastLoc.longitude * 100.0) / 100.0
                    coarseLatLonLabel = "Coarse GPS ($latRounded, $lonRounded)"
                }
            }
        }

        val cal = java.util.Calendar.getInstance().apply { timeInMillis = nowMillis }
        val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val day = cal.get(java.util.Calendar.DAY_OF_WEEK)
        val isWorkday = day in java.util.Calendar.MONDAY..java.util.Calendar.FRIDAY

        val effectiveProfile = if (explicitProfile != ContextLocationProfile.AUTO_DETECT) {
            explicitProfile
        } else {
            when {
                isWorkday && hour in 9..16 -> ContextLocationProfile.WORK
                isWorkday && hour in 17..18 -> ContextLocationProfile.LEARNING
                hour >= 19 || hour < 7 || !isWorkday -> ContextLocationProfile.HOME
                else -> ContextLocationProfile.ON_THE_GO
            }
        }

        val sourceLabel = when {
            explicitProfile != ContextLocationProfile.AUTO_DETECT -> "Place Profile: ${effectiveProfile.displayLabel}"
            coarseLatLonLabel != null -> "${effectiveProfile.displayLabel} • $coarseLatLonLabel"
            else -> "${effectiveProfile.displayLabel} (Smart Schedule Fallback)"
        }

        return ResolvedLocationContext(
            effectiveProfile = effectiveProfile,
            hasCoarseLocationPermission = hasCoarsePermission,
            coarseLocationSummary = coarseLatLonLabel,
            displaySummary = sourceLabel
        )
    }

    // -------------------------------------------------------------------------
    // Quiet Mode (Temporary Wake-Word Detection Suspension)
    // -------------------------------------------------------------------------

    fun isQuietModeEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _quietModeEnabled.value
    }

    fun setQuietModeEnabled(context: Context, enabled: Boolean): Boolean {
        ensureInitialized(context)
        _quietModeEnabled.value = enabled
        prefs(context).edit().putBoolean(KEY_QUIET_MODE_ENABLED, enabled).apply()
        com.example.voice.WakeWordVoiceService.setQuietMode(enabled, context)
        return enabled
    }

    fun toggleQuietMode(context: Context): Boolean {
        ensureInitialized(context)
        return setQuietModeEnabled(context, !_quietModeEnabled.value)
    }

    // -------------------------------------------------------------------------
    // User-Configurable Context-to-Chat Trigger Rules
    // -------------------------------------------------------------------------

    private fun parseContextTriggerRules(raw: String?): Map<ContextTriggerType, ContextChatTriggerRule> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = mutableMapOf<ContextTriggerType, ContextChatTriggerRule>()
        raw.split(";;").forEach { entry ->
            val parts = entry.split("::")
            if (parts.size >= 2) {
                val type = ContextTriggerType.fromName(parts[0].trim())
                val chatId = parts[1].trim().toLongOrNull()
                val autoOpen = parts.getOrNull(2)?.trim()?.toBooleanStrictOrNull() ?: false
                val enabled = parts.getOrNull(3)?.trim()?.toBooleanStrictOrNull() ?: true
                if (type != null && chatId != null && chatId > 0L) {
                    result[type] = ContextChatTriggerRule(
                        contextType = type,
                        targetChatId = chatId,
                        autoOpenDirectly = autoOpen,
                        isEnabled = enabled
                    )
                }
            }
        }
        return result
    }

    private fun serializeContextTriggerRules(map: Map<ContextTriggerType, ContextChatTriggerRule>): String {
        return map.values
            .filter { it.targetChatId > 0L }
            .joinToString(";;") {
                "${it.contextType.name}::${it.targetChatId}::${it.autoOpenDirectly}::${it.isEnabled}"
            }
    }

    fun setContextTriggerRule(
        context: Context,
        contextType: ContextTriggerType,
        targetChatId: Long,
        autoOpenDirectly: Boolean = false,
        isEnabled: Boolean = true
    ): Map<ContextTriggerType, ContextChatTriggerRule> {
        ensureInitialized(context)
        val updated = _contextTriggerRules.value.toMutableMap().apply {
            if (targetChatId <= 0L) {
                remove(contextType)
            } else {
                put(
                    contextType,
                    ContextChatTriggerRule(
                        contextType = contextType,
                        targetChatId = targetChatId,
                        autoOpenDirectly = autoOpenDirectly,
                        isEnabled = isEnabled
                    )
                )
            }
        }.toMap()
        _contextTriggerRules.value = updated
        prefs(context).edit()
            .putString(KEY_CONTEXT_TRIGGER_RULES, serializeContextTriggerRules(updated))
            .apply()
        return updated
    }

    fun removeContextTriggerRule(
        context: Context,
        contextType: ContextTriggerType
    ): Map<ContextTriggerType, ContextChatTriggerRule> {
        return setContextTriggerRule(context, contextType, targetChatId = -1L)
    }

    /**
     * Evaluates active user-configured [ContextChatTriggerRule]s against the current
     * time of day, location profile, and recent chat activity.
     */
    fun resolveConfiguredContextTriggerMatch(
        chats: List<com.example.data.model.ChatSession>,
        rules: Map<ContextTriggerType, ContextChatTriggerRule> = _contextTriggerRules.value,
        locationProfile: ContextLocationProfile = _activeLocationProfile.value,
        nowMillis: Long = System.currentTimeMillis()
    ): Pair<ContextChatTriggerRule, com.example.data.model.ChatSession>? {
        val activeChats = chats.filter { !it.isDeleted }
        if (activeChats.isEmpty() || rules.isEmpty()) return null

        val cal = java.util.Calendar.getInstance().apply { timeInMillis = nowMillis }
        val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val day = cal.get(java.util.Calendar.DAY_OF_WEEK)
        val isWorkday = day in java.util.Calendar.MONDAY..java.util.Calendar.FRIDAY

        val activeContextTypes = buildList {
            when (locationProfile) {
                ContextLocationProfile.WORK -> add(ContextTriggerType.LOCATION_WORK)
                ContextLocationProfile.HOME -> add(ContextTriggerType.LOCATION_HOME)
                ContextLocationProfile.LEARNING -> add(ContextTriggerType.LOCATION_LEARNING)
                else -> Unit
            }
            if (isWorkday && hour in 9..17) add(ContextTriggerType.WORK_HOURS)
            if (hour in 5..11) add(ContextTriggerType.MORNING_ROUTINE)
            if (hour >= 18 || hour < 5) add(ContextTriggerType.EVENING_RELAX)
            if (!isWorkday) add(ContextTriggerType.WEEKEND)
            add(ContextTriggerType.RECENTLY_ACTIVE)
        }

        for (ctxType in activeContextTypes) {
            val rule = rules[ctxType] ?: continue
            if (!rule.isEnabled) continue
            val matchedChat = activeChats.firstOrNull { it.id == rule.targetChatId }
            if (matchedChat != null) {
                return rule to matchedChat
            }
        }
        return null
    }

    // -------------------------------------------------------------------------
    // Chat Importance Reordering & Custom Chat Profile Metadata
    // -------------------------------------------------------------------------

    private fun parseIntMap(serialized: String?): Map<Long, Int> {
        if (serialized.isNullOrBlank()) return emptyMap()
        val result = mutableMapOf<Long, Int>()
        serialized.split(";").forEach { entry ->
            val parts = entry.split("=", limit = 2)
            if (parts.size == 2) {
                val id = parts[0].trim().toLongOrNull()
                val order = parts[1].trim().toIntOrNull()
                if (id != null && id > 0L && order != null) {
                    result[id] = order
                }
            }
        }
        return result
    }

    private fun serializeIntMap(map: Map<Long, Int>): String {
        return map.entries.joinToString(";") { "${it.key}=${it.value}" }
    }

    fun moveChatImportanceOrder(
        context: Context,
        chatId: Long,
        currentOrderedChatIds: List<Long>,
        moveUp: Boolean
    ): Map<Long, Int> {
        ensureInitialized(context)
        val mutableIds = currentOrderedChatIds.distinct().toMutableList()
        val index = mutableIds.indexOf(chatId)
        if (index == -1) return _chatImportanceOrderMap.value
        val targetIndex = if (moveUp) index - 1 else index + 1
        if (targetIndex !in mutableIds.indices) return _chatImportanceOrderMap.value

        val swapped = mutableIds[targetIndex]
        mutableIds[targetIndex] = chatId
        mutableIds[index] = swapped

        val updatedMap = mutableIds.mapIndexed { idx, id -> id to idx }.toMap()
        _chatImportanceOrderMap.value = updatedMap
        prefs(context).edit()
            .putString(KEY_CHAT_IMPORTANCE_ORDER_MAP, serializeIntMap(updatedMap))
            .apply()
        return updatedMap
    }

    fun setChatProfileAvatar(context: Context, chatId: Long, avatarPresetOrUri: String?) {
        if (chatId <= 0L) return
        ensureInitialized(context)
        val clean = avatarPresetOrUri?.trim()?.takeIf { it.isNotBlank() }
        val updated = _chatAvatarMap.value.toMutableMap().apply {
            if (clean == null) remove(chatId) else put(chatId, clean)
        }.toMap()
        _chatAvatarMap.value = updated
        prefs(context).edit()
            .putString(KEY_CHAT_AVATAR_MAP, serializeCategoryMap(updated))
            .apply()
    }

    fun getChatProfileAvatar(context: Context, chatId: Long): String? {
        ensureInitialized(context)
        return _chatAvatarMap.value[chatId]
    }

    fun setChatInitialPrompt(context: Context, chatId: Long, initialPrompt: String?) {
        if (chatId <= 0L) return
        ensureInitialized(context)
        val clean = initialPrompt?.trim()?.takeIf { it.isNotBlank() }
        val updated = _chatInitialPromptMap.value.toMutableMap().apply {
            if (clean == null) remove(chatId) else put(chatId, clean)
        }.toMap()
        _chatInitialPromptMap.value = updated
        prefs(context).edit()
            .putString(KEY_CHAT_INITIAL_PROMPT_MAP, serializeCategoryMap(updated))
            .apply()
    }

    fun getChatInitialPrompt(context: Context, chatId: Long): String? {
        ensureInitialized(context)
        return _chatInitialPromptMap.value[chatId]
    }

    // -------------------------------------------------------------------------
    // Wake Word Action Mappings & Category Wake Words
    // -------------------------------------------------------------------------

    private fun parseWakeWordActionMap(raw: String?): Map<String, WakeWordActionType> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = mutableMapOf<String, WakeWordActionType>()
        raw.split(";;").forEach { entry ->
            val parts = entry.split("::", limit = 2)
            if (parts.size == 2) {
                val phrase = parts[0].trim().lowercase(java.util.Locale.ROOT)
                val action = WakeWordActionType.fromName(parts[1].trim())
                if (phrase.isNotBlank()) {
                    result[phrase] = action
                }
            }
        }
        return result
    }

    private fun serializeWakeWordActionMap(map: Map<String, WakeWordActionType>): String {
        return map.entries
            .filter { it.key.isNotBlank() }
            .joinToString(";;") { "${it.key.trim().lowercase(java.util.Locale.ROOT)}::${it.value.name}" }
    }

    fun setWakeWordAction(
        context: Context,
        phrase: String,
        actionType: WakeWordActionType
    ): Map<String, WakeWordActionType> {
        ensureInitialized(context)
        val key = phrase.trim().lowercase(java.util.Locale.ROOT)
        if (key.isBlank()) return _wakeWordActionMap.value
        val updated = _wakeWordActionMap.value.toMutableMap().apply {
            put(key, actionType)
        }.toMap()
        _wakeWordActionMap.value = updated
        prefs(context).edit()
            .putString(KEY_WAKE_WORD_ACTION_MAP, serializeWakeWordActionMap(updated))
            .apply()
        return updated
    }

    fun getWakeWordAction(context: Context, phrase: String): WakeWordActionType {
        ensureInitialized(context)
        return _wakeWordActionMap.value[phrase.trim().lowercase(java.util.Locale.ROOT)]
            ?: WakeWordActionType.OPEN_CHAT
    }

    fun setWakeWordStarterPrompt(
        context: Context,
        phrase: String,
        starterPrompt: String?,
        newChatTitle: String? = null
    ) {
        ensureInitialized(context)
        val key = phrase.trim().lowercase(java.util.Locale.ROOT)
        if (key.isBlank()) return
        val cleanPrompt = starterPrompt?.trim()?.takeIf { it.isNotBlank() }
        val updatedPrompts = _wakeWordStarterPromptMap.value.toMutableMap().apply {
            if (cleanPrompt == null) remove(key) else put(key, cleanPrompt)
        }.toMap()
        _wakeWordStarterPromptMap.value = updatedPrompts

        val cleanTitle = newChatTitle?.trim()?.takeIf { it.isNotBlank() }
        val updatedTitles = _wakeWordNewChatTitleMap.value.toMutableMap().apply {
            if (cleanTitle == null) remove(key) else put(key, cleanTitle)
        }.toMap()
        _wakeWordNewChatTitleMap.value = updatedTitles

        prefs(context).edit()
            .putString(KEY_WAKE_WORD_STARTER_PROMPT_MAP, serializeStringKeyValueMap(updatedPrompts))
            .putString(KEY_WAKE_WORD_NEW_CHAT_TITLE_MAP, serializeStringKeyValueMap(updatedTitles))
            .apply()
    }

    fun getWakeWordStarterPrompt(context: Context, phrase: String): String? {
        ensureInitialized(context)
        return _wakeWordStarterPromptMap.value[phrase.trim().lowercase(java.util.Locale.ROOT)]
    }

    fun getWakeWordNewChatTitle(context: Context, phrase: String): String? {
        ensureInitialized(context)
        return _wakeWordNewChatTitleMap.value[phrase.trim().lowercase(java.util.Locale.ROOT)]
    }

    fun getWakeWordActionMetadata(context: Context, phrase: String): WakeWordActionMetadata {
        return WakeWordActionMetadata(
            actionType = getWakeWordAction(context, phrase),
            newChatTitle = getWakeWordNewChatTitle(context, phrase),
            starterPrompt = getWakeWordStarterPrompt(context, phrase)
        )
    }

    fun encodeWakeWordActionMetadata(
        actionType: WakeWordActionType,
        newChatTitle: String? = null,
        starterPrompt: String? = null
    ): String {
        val cleanTitle = newChatTitle?.trim().orEmpty().replace("|", " ").take(64)
        val cleanPrompt = starterPrompt?.trim().orEmpty().replace("|", " ").take(140)
        return "ACT:${actionType.name}|TITLE:$cleanTitle|PROMPT:$cleanPrompt".take(255)
    }

    fun decodeWakeWordActionMetadata(metadata: String?): WakeWordActionMetadata {
        if (metadata.isNullOrBlank()) return WakeWordActionMetadata()
        if (!metadata.startsWith("ACT:")) {
            return WakeWordActionMetadata(actionType = WakeWordActionType.OPEN_CHAT)
        }
        val parts = metadata.split("|")
        var action = WakeWordActionType.OPEN_CHAT
        var title: String? = null
        var prompt: String? = null
        parts.forEach { part ->
            when {
                part.startsWith("ACT:") -> {
                    action = WakeWordActionType.fromName(part.removePrefix("ACT:"))
                }
                part.startsWith("TITLE:") -> {
                    title = part.removePrefix("TITLE:").trim().takeIf { it.isNotBlank() }
                }
                part.startsWith("PROMPT:") -> {
                    prompt = part.removePrefix("PROMPT:").trim().takeIf { it.isNotBlank() }
                }
            }
        }
        return WakeWordActionMetadata(
            actionType = action,
            newChatTitle = title,
            starterPrompt = prompt
        )
    }

    private fun parseStringKeyValueMap(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = mutableMapOf<String, String>()
        raw.split(";;").forEach { entry ->
            val parts = entry.split("::", limit = 2)
            if (parts.size == 2) {
                val k = parts[0].trim()
                val v = parts[1].trim()
                if (k.isNotBlank() && v.isNotBlank()) {
                    result[k] = v
                }
            }
        }
        return result
    }

    private fun serializeStringKeyValueMap(map: Map<String, String>): String {
        return map.entries
            .filter { it.key.isNotBlank() && it.value.isNotBlank() }
            .joinToString(";;") { "${it.key.trim()}::${it.value.trim()}" }
    }

    fun setCategoryWakeWord(context: Context, category: String, wakePhrase: String?): Map<String, String> {
        ensureInitialized(context)
        val cleanCategory = category.trim()
        if (cleanCategory.isBlank()) return _categoryWakeWordMap.value
        val cleanPhrase = wakePhrase?.trim()?.takeIf { it.isNotBlank() }
        val updated = _categoryWakeWordMap.value.toMutableMap().apply {
            if (cleanPhrase == null) remove(cleanCategory) else put(cleanCategory, cleanPhrase)
        }.toMap()
        _categoryWakeWordMap.value = updated
        prefs(context).edit()
            .putString(KEY_CATEGORY_WAKE_WORD_MAP, serializeStringKeyValueMap(updated))
            .apply()
        return updated
    }

    // -------------------------------------------------------------------------
    // Adventure Engine Multiplayer Presence & "Always Offline" (Stealth Mode)
    // -------------------------------------------------------------------------

    private fun parseStringSetCsv(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return raw.split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toSet()
    }

    fun isStealthModeEnabled(context: Context): Boolean {
        ensureInitialized(context)
        return _isStealthMode.value
    }

    /**
     * Persists the "Always Offline" ([isStealthMode]) privacy toggle in [SharedPreferences].
     * When `true`, [com.example.game.PlayerPresenceCoordinator] pushes `isOnline = false` and
     * `currentActiveChatTitle = "Offline"` to Firestore (`presence/{uid}`).
     */
    fun setStealthModeEnabled(context: Context, enabled: Boolean): Boolean {
        ensureInitialized(context)
        prefs(context).edit().putBoolean(KEY_ADVENTURE_STEALTH_MODE, enabled).apply()
        _isStealthMode.value = enabled
        return enabled
    }

    fun toggleStealthMode(context: Context): Boolean {
        ensureInitialized(context)
        return setStealthModeEnabled(context, !_isStealthMode.value)
    }

    fun addPinnedFriendUid(context: Context, odinUid: String): Set<String> {
        ensureInitialized(context)
        val clean = odinUid.trim()
        if (clean.isBlank()) return _pinnedFriendUids.value
        val updated = _pinnedFriendUids.value + clean
        _pinnedFriendUids.value = updated
        prefs(context).edit()
            .putString(KEY_PINNED_FRIEND_UIDS, updated.joinToString(","))
            .apply()
        return updated
    }

    fun removePinnedFriendUid(context: Context, odinUid: String): Set<String> {
        ensureInitialized(context)
        val clean = odinUid.trim()
        val updated = _pinnedFriendUids.value - clean
        _pinnedFriendUids.value = updated
        prefs(context).edit()
            .putString(KEY_PINNED_FRIEND_UIDS, updated.joinToString(","))
            .apply()
        return updated
    }

    fun getOrCreateLocalAdventurerUid(context: Context): String {
        ensureInitialized(context)
        val sp = prefs(context)
        val existing = sp.getString(KEY_LOCAL_ADVENTURER_UID, null)?.trim()
        if (!existing.isNullOrBlank()) return existing
        val generated = "odin_" + java.util.UUID.randomUUID().toString().replace("-", "").take(12)
        sp.edit().putString(KEY_LOCAL_ADVENTURER_UID, generated).apply()
        return generated
    }

    // =========================================================================
    // Top Search Bar History & Smart Chat Routing on Wake ("Default Chat on Wake")
    // =========================================================================

    const val KEY_SEARCH_HISTORY = "home_search_history_entries_v1"
    const val MAX_SEARCH_HISTORY_ITEMS = 10
    const val KEY_DEFAULT_WAKE_ROUTING_MODE = "default_wake_chat_routing_mode"
    const val KEY_LAST_ACTIVE_CHAT_ID = "last_active_chat_id_for_wake"
    const val KEY_DESIGNATED_WAKE_FAVORITE_CHAT_ID = "designated_wake_favorite_chat_id"

    private val _searchHistory = MutableStateFlow<List<String>>(emptyList())
    val searchHistory: StateFlow<List<String>> = _searchHistory.asStateFlow()

    private val _defaultWakeRoutingMode = MutableStateFlow(DefaultWakeChatRoutingMode.LAST_ACTIVE_CHAT)
    val defaultWakeRoutingMode: StateFlow<DefaultWakeChatRoutingMode> = _defaultWakeRoutingMode.asStateFlow()

    private val _lastActiveChatId = MutableStateFlow(0L)
    val lastActiveChatId: StateFlow<Long> = _lastActiveChatId.asStateFlow()

    private val _designatedWakeFavoriteChatId = MutableStateFlow(0L)
    val designatedWakeFavoriteChatId: StateFlow<Long> = _designatedWakeFavoriteChatId.asStateFlow()

    fun getSearchHistory(context: Context): List<String> {
        ensureInitialized(context)
        val raw = prefs(context).getString(KEY_SEARCH_HISTORY, null).orEmpty()
        val parsed = raw.split("\u001F").map { it.trim() }.filter { it.isNotBlank() }.distinct().take(MAX_SEARCH_HISTORY_ITEMS)
        _searchHistory.value = parsed
        return parsed
    }

    fun addSearchHistoryQuery(context: Context, query: String): List<String> {
        ensureInitialized(context)
        val clean = query.trim()
        if (clean.length < 2) return getSearchHistory(context)
        val current = getSearchHistory(context)
        val updated = (listOf(clean) + current.filterNot { it.equals(clean, ignoreCase = true) })
            .take(MAX_SEARCH_HISTORY_ITEMS)
        _searchHistory.value = updated
        prefs(context).edit().putString(KEY_SEARCH_HISTORY, updated.joinToString("\u001F")).apply()
        return updated
    }

    fun removeSearchHistoryQuery(context: Context, query: String): List<String> {
        ensureInitialized(context)
        val clean = query.trim()
        val updated = getSearchHistory(context).filterNot { it.equals(clean, ignoreCase = true) }
        _searchHistory.value = updated
        prefs(context).edit().putString(KEY_SEARCH_HISTORY, updated.joinToString("\u001F")).apply()
        return updated
    }

    fun clearSearchHistory(context: Context): List<String> {
        ensureInitialized(context)
        _searchHistory.value = emptyList()
        prefs(context).edit().remove(KEY_SEARCH_HISTORY).apply()
        return emptyList()
    }

    fun getDefaultWakeRoutingMode(context: Context): DefaultWakeChatRoutingMode {
        ensureInitialized(context)
        val raw = prefs(context).getString(KEY_DEFAULT_WAKE_ROUTING_MODE, null)
        val mode = DefaultWakeChatRoutingMode.fromName(raw)
        _defaultWakeRoutingMode.value = mode
        return mode
    }

    fun setDefaultWakeRoutingMode(context: Context, mode: DefaultWakeChatRoutingMode) {
        ensureInitialized(context)
        _defaultWakeRoutingMode.value = mode
        prefs(context).edit().putString(KEY_DEFAULT_WAKE_ROUTING_MODE, mode.name).apply()
    }

    fun getLastActiveChatId(context: Context): Long {
        ensureInitialized(context)
        val id = prefs(context).getLong(KEY_LAST_ACTIVE_CHAT_ID, 0L)
        _lastActiveChatId.value = id
        return id
    }

    fun setLastActiveChatId(context: Context, chatId: Long) {
        if (chatId <= 0L) return
        ensureInitialized(context)
        _lastActiveChatId.value = chatId
        prefs(context).edit().putLong(KEY_LAST_ACTIVE_CHAT_ID, chatId).apply()
    }

    fun getDesignatedWakeFavoriteChatId(context: Context): Long {
        ensureInitialized(context)
        val id = prefs(context).getLong(KEY_DESIGNATED_WAKE_FAVORITE_CHAT_ID, 0L)
        _designatedWakeFavoriteChatId.value = id
        return id
    }

    fun setDesignatedWakeFavoriteChatId(context: Context, chatId: Long) {
        ensureInitialized(context)
        _designatedWakeFavoriteChatId.value = chatId
        prefs(context).edit().putLong(KEY_DESIGNATED_WAKE_FAVORITE_CHAT_ID, chatId).apply()
    }

    fun getGeminiModelTier(context: Context? = null): GeminiModelTier {
        if (context != null) {
            ensureInitialized(context)
            val raw = prefs(context).getString(KEY_GEMINI_MODEL_TIER, null)
            if (!raw.isNullOrBlank()) {
                val parsed = GeminiModelTier.fromNameOrLabel(raw)
                if (parsed != _geminiModelTier.value) {
                    _geminiModelTier.value = parsed
                    com.example.ai.GeminiRepository.onModelTierUpdated(parsed)
                }
            }
        }
        return _geminiModelTier.value
    }

    fun setGeminiModelTier(context: Context?, tier: GeminiModelTier): GeminiModelTier {
        if (context != null) {
            ensureInitialized(context)
            prefs(context).edit().putString(KEY_GEMINI_MODEL_TIER, tier.name).apply()
        }
        _geminiModelTier.value = tier
        com.example.ai.GeminiRepository.onModelTierUpdated(tier)
        return tier
    }

    fun setGeminiModelTier(tier: GeminiModelTier): GeminiModelTier {
        return setGeminiModelTier(context = null, tier = tier)
    }

    fun getGeminiProcessingMode(context: Context? = null): GeminiProcessingMode {
        if (context != null) {
            ensureInitialized(context)
            val raw = prefs(context).getString(KEY_GEMINI_PROCESSING_MODE, null)
            if (!raw.isNullOrBlank()) {
                val parsed = GeminiProcessingMode.fromName(raw)
                if (parsed != _geminiProcessingMode.value) {
                    _geminiProcessingMode.value = parsed
                    com.example.ai.GeminiRepository.onProcessingModeUpdated(parsed)
                }
            }
        }
        return _geminiProcessingMode.value
    }

    fun setGeminiProcessingMode(
        context: Context?,
        mode: GeminiProcessingMode
    ): GeminiProcessingMode {
        if (context != null) {
            ensureInitialized(context)
            prefs(context).edit().putString(KEY_GEMINI_PROCESSING_MODE, mode.name).apply()
        }
        _geminiProcessingMode.value = mode
        com.example.ai.GeminiRepository.onProcessingModeUpdated(mode)
        return mode
    }

    fun setGeminiProcessingMode(mode: GeminiProcessingMode): GeminiProcessingMode {
        return setGeminiProcessingMode(context = null, mode = mode)
    }

    fun toggleGeminiProcessingMode(context: Context? = null): GeminiProcessingMode {
        val next = if (getGeminiProcessingMode(context) == GeminiProcessingMode.ONLINE) {
            GeminiProcessingMode.OFFLINE
        } else {
            GeminiProcessingMode.ONLINE
        }
        return setGeminiProcessingMode(context, next)
    }

    fun isOfflineProcessingMode(context: Context? = null): Boolean {
        return getGeminiProcessingMode(context) == GeminiProcessingMode.OFFLINE
    }

    /**
     * Resolves the target chat ID according to the user's configured [DefaultWakeChatRoutingMode].
     * Returns `-1L` when [DefaultWakeChatRoutingMode.CREATE_NEW_CHAT] is active so the caller creates
     * a fresh chat session.
     */
    fun resolveDefaultWakeTargetChatId(
        context: Context,
        chats: List<com.example.data.model.ChatSession>
    ): Long? {
        val activeChats = chats.filter { !it.isDeleted && it.id > 0L }
        val mode = getDefaultWakeRoutingMode(context)
        return when (mode) {
            DefaultWakeChatRoutingMode.CREATE_NEW_CHAT -> -1L
            DefaultWakeChatRoutingMode.LAST_ACTIVE_CHAT -> {
                val lastId = getLastActiveChatId(context)
                activeChats.firstOrNull { it.id == lastId }?.id
                    ?: activeChats.maxByOrNull { it.lastUpdatedAt }?.id
                    ?: activeChats.firstOrNull { it.isDefaultWakeChat }?.id
                    ?: activeChats.firstOrNull()?.id
            }
            DefaultWakeChatRoutingMode.PINNED_FAVORITE_CHAT -> {
                val designatedId = getDesignatedWakeFavoriteChatId(context)
                val favorites = _favoriteChatIds.value
                val pinned = _pinnedChatIds.value
                activeChats.firstOrNull { it.id == designatedId }?.id
                    ?: activeChats.firstOrNull { it.isPinned || pinned.contains(it.id) || favorites.contains(it.id) }?.id
                    ?: activeChats.firstOrNull { it.isDefaultWakeChat }?.id
                    ?: activeChats.firstOrNull()?.id
            }
        }
    }

    fun getNotificationDeliveryMode(context: Context): NotificationDeliveryMode {
        ensureInitialized(context)
        return _notificationDeliveryMode.value
    }

    fun setNotificationDeliveryMode(context: Context, mode: NotificationDeliveryMode) {
        ensureInitialized(context)
        _notificationDeliveryMode.value = mode
        prefs(context).edit()
            .putString(KEY_NOTIFICATION_DELIVERY_MODE, mode.name)
            .apply()
    }

    /**
     * Triggers the high-contrast AMOLED perimeter [com.example.ui.components.CriticalScreenEdgeDazzleOverlay]
     * across ALL notification modes (Audible, Vibration, Silent) so critical tasks, alarms, and
     * variable thresholds are never missed on the Samsung Galaxy Note 20 5G.
     */
    fun triggerCriticalScreenDazzle(
        context: Context? = null,
        title: String,
        subtitle: String = "",
        categoryLabel: String = "CRITICAL"
    ): CriticalDazzleAlertState {
        if (context != null) {
            ensureInitialized(context)
        }
        val modeSnapshot = _notificationDeliveryMode.value
        val alert = CriticalDazzleAlertState(
            alertId = System.currentTimeMillis(),
            title = title.trim().ifBlank { "Critical Alert" },
            subtitle = subtitle.trim().ifBlank { "Delivery mode: ${modeSnapshot.displayLabel}" },
            categoryLabel = categoryLabel.trim().ifBlank { "CRITICAL" },
            deliveryMode = modeSnapshot,
            triggeredAtMs = System.currentTimeMillis()
        )
        _activeCriticalDazzleAlert.value = alert
        return alert
    }

    fun dismissCriticalScreenDazzle() {
        _activeCriticalDazzleAlert.value = null
    }

    private fun parseCustomWakeAliases(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return raw.split("\u001F", ",")
            .map { it.trim().lowercase(java.util.Locale.US).replace(Regex("\\s+"), " ") }
            .filter { it.isNotBlank() }
            .toCollection(LinkedHashSet())
    }

    private fun serializeCustomWakeAliases(aliases: Collection<String>): String {
        return aliases
            .map { it.trim().lowercase(java.util.Locale.US).replace(Regex("\\s+"), " ") }
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString("\u001F")
    }

    fun getWakeWordSensitivityThreshold(context: Context? = null): Float {
        if (context != null) {
            ensureInitialized(context)
            val sp = prefs(context)
            if (sp.contains(KEY_WAKE_WORD_SENSITIVITY_THRESHOLD)) {
                val persisted = sp.getFloat(
                    KEY_WAKE_WORD_SENSITIVITY_THRESHOLD,
                    DEFAULT_WAKE_WORD_SENSITIVITY_THRESHOLD
                ).coerceIn(MIN_WAKE_WORD_SENSITIVITY_THRESHOLD, MAX_WAKE_WORD_SENSITIVITY_THRESHOLD)
                _wakeWordSensitivityThresholdState.value = persisted
            }
        }
        return _wakeWordSensitivityThresholdState.value.coerceIn(
            MIN_WAKE_WORD_SENSITIVITY_THRESHOLD,
            MAX_WAKE_WORD_SENSITIVITY_THRESHOLD
        )
    }

    fun setWakeWordSensitivityThreshold(context: Context?, threshold: Float): Float {
        val coerced = threshold.coerceIn(
            MIN_WAKE_WORD_SENSITIVITY_THRESHOLD,
            MAX_WAKE_WORD_SENSITIVITY_THRESHOLD
        )
        _wakeWordSensitivityThresholdState.value = coerced
        val targetCtx = context?.applicationContext ?: context ?: appContextRef
        if (targetCtx != null) {
            ensureInitialized(targetCtx)
            LocalSettingsAndVoiceStore.updateAndPersist(targetCtx, mirrorToCloud = false) { state ->
                state.copy(
                    autoCalibration = state.autoCalibration.copy(
                        wakeSensitivityThreshold = coerced
                    )
                )
            }
            prefs(targetCtx).edit()
                .putFloat(KEY_WAKE_WORD_SENSITIVITY_THRESHOLD, coerced)
                .apply()
            val ds = bindStudioDataStore(targetCtx)
            settingsIoScope.launch {
                runCatching {
                    ds.edit { preferences ->
                        preferences[WAKE_SENSITIVITY_THRESHOLD_PREF] = coerced
                    }
                }
            }
        }
        return coerced
    }

    fun getWakeWordEnvironmentPreset(context: Context? = null): WakeWordEnvironmentPreset {
        if (context != null) {
            ensureInitialized(context)
            val sp = prefs(context)
            if (sp.contains(KEY_WAKE_WORD_ENVIRONMENT_PRESET)) {
                val persisted = WakeWordEnvironmentPreset.fromName(
                    sp.getString(KEY_WAKE_WORD_ENVIRONMENT_PRESET, WakeWordEnvironmentPreset.RELAXED_FAR_FIELD.name)
                )
                _wakeWordEnvironmentPresetState.value = persisted
            }
        }
        return _wakeWordEnvironmentPresetState.value
    }

    fun setWakeWordEnvironmentPreset(
        context: Context?,
        preset: WakeWordEnvironmentPreset
    ): WakeWordEnvironmentPreset {
        _wakeWordEnvironmentPresetState.value = preset
        val targetCtx = context?.applicationContext ?: context ?: appContextRef
        if (targetCtx != null) {
            ensureInitialized(targetCtx)
            prefs(targetCtx).edit()
                .putString(KEY_WAKE_WORD_ENVIRONMENT_PRESET, preset.name)
                .apply()
            val ds = bindStudioDataStore(targetCtx)
            settingsIoScope.launch {
                runCatching {
                    ds.edit { preferences ->
                        preferences[WAKE_ENV_PRESET_PREF] = preset.name
                    }
                }
            }
        }
        return preset
    }

    fun getCustomWakeAliases(context: Context? = null): Set<String> {
        if (context != null) {
            ensureInitialized(context)
            val sp = prefs(context)
            if (sp.contains(KEY_CUSTOM_WAKE_ALIASES)) {
                _customWakeAliasesState.value = parseCustomWakeAliases(
                    sp.getString(KEY_CUSTOM_WAKE_ALIASES, "")
                )
            }
        }
        return _customWakeAliasesState.value
    }

    fun setCustomWakeAliases(context: Context?, aliases: Collection<String>): Set<String> {
        val normalized = aliases
            .map { it.trim().lowercase(java.util.Locale.US).replace(Regex("\\s+"), " ") }
            .filter { it.isNotBlank() }
            .toCollection(LinkedHashSet())
        _customWakeAliasesState.value = normalized
        val serialized = serializeCustomWakeAliases(normalized)
        val targetCtx = context?.applicationContext ?: context ?: appContextRef
        if (targetCtx != null) {
            ensureInitialized(targetCtx)
            prefs(targetCtx).edit()
                .putString(KEY_CUSTOM_WAKE_ALIASES, serialized)
                .apply()
            val ds = bindStudioDataStore(targetCtx)
            settingsIoScope.launch {
                runCatching {
                    ds.edit { preferences ->
                        preferences[CUSTOM_WAKE_ALIASES_PREF] = serialized
                    }
                }
            }
        }
        return normalized
    }

    fun addCustomWakeAlias(context: Context?, alias: String): Set<String> {
        val clean = alias.trim().lowercase(java.util.Locale.US).replace(Regex("\\s+"), " ")
        if (clean.isBlank()) return getCustomWakeAliases(context)
        val updated = LinkedHashSet(getCustomWakeAliases(context)).apply { add(clean) }
        return setCustomWakeAliases(context, updated)
    }

    fun removeCustomWakeAlias(context: Context?, alias: String): Set<String> {
        val clean = alias.trim().lowercase(java.util.Locale.US).replace(Regex("\\s+"), " ")
        val updated = getCustomWakeAliases(context).filterNot { it.equals(clean, ignoreCase = true) }
        return setCustomWakeAliases(context, updated)
    }

    const val MIN_DICTATION_SILENCE_FLOOR_MS = 1_500L
    const val MAX_DICTATION_SILENCE_CEIL_MS = 15_000L

    fun clampDictationSilenceThresholdMs(ms: Long): Long {
        if (ms <= 0L) return 0L
        return ms.coerceIn(MIN_DICTATION_SILENCE_FLOOR_MS, MAX_DICTATION_SILENCE_CEIL_MS)
    }

    fun getDictationSilenceThresholdSec(context: Context? = null): Int {
        if (context != null) {
            ensureInitialized(context)
            val sp = prefs(context)
            if (sp.contains(KEY_DICTATION_SILENCE_THRESHOLD_SEC)) {
                val raw = sp.getInt(
                    KEY_DICTATION_SILENCE_THRESHOLD_SEC,
                    DEFAULT_DICTATION_SILENCE_THRESHOLD_SEC
                ).coerceIn(MIN_DICTATION_SILENCE_THRESHOLD_SEC, MAX_DICTATION_SILENCE_THRESHOLD_SEC)
                _dictationSilenceThresholdSecState.value = if (raw == 1) 2 else raw
            }
        }
        val current = _dictationSilenceThresholdSecState.value
        return if (current == 1) 2 else current
    }

    fun setDictationSilenceThresholdSec(context: Context?, seconds: Int): Int {
        val rawClamped = seconds.coerceIn(MIN_DICTATION_SILENCE_THRESHOLD_SEC, MAX_DICTATION_SILENCE_THRESHOLD_SEC)
        val clamped = if (rawClamped == 1) 2 else rawClamped
        _dictationSilenceThresholdSecState.value = clamped
        val targetCtx = context?.applicationContext ?: context ?: appContextRef
        if (targetCtx != null) {
            ensureInitialized(targetCtx)
            prefs(targetCtx).edit()
                .putInt(KEY_DICTATION_SILENCE_THRESHOLD_SEC, clamped)
                .apply()
            val ds = bindStudioDataStore(targetCtx)
            settingsIoScope.launch {
                runCatching {
                    ds.edit { preferences ->
                        preferences[DICTATION_SILENCE_THRESHOLD_SEC_PREF] = clamped
                    }
                }
            }
        }
        return clamped
    }

    fun isManualVadOffsetEnabled(context: Context? = null): Boolean {
        if (context != null) {
            ensureInitialized(context)
        }
        return _manualVadOffsetEnabledState.value
    }

    fun getManualVadOffsetTargetDb(context: Context? = null): Float {
        if (context != null) {
            ensureInitialized(context)
        }
        return _manualVadOffsetTargetDbState.value
    }

    fun setManualVadOffsetEnabled(context: Context?, enabled: Boolean): Boolean {
        val targetCtx = context?.applicationContext ?: context ?: appContextRef
        if (targetCtx != null) {
            ensureInitialized(targetCtx)
        }
        val effectiveOffset = if (enabled) {
            val remembered = _manualVadOffsetTargetDbState.value.coerceIn(
                MIN_AMBIENT_NOISE_FLOOR_OFFSET_DB,
                MAX_AMBIENT_NOISE_FLOOR_OFFSET_DB
            )
            if (remembered > 0f) remembered else DEFAULT_MANUAL_VAD_OFFSET_TARGET_DB
        } else {
            0f
        }
        _manualVadOffsetEnabledState.value = enabled
        _ambientNoiseFloorOffsetDbState.value = effectiveOffset
        if (enabled && _manualVadOffsetTargetDbState.value <= 0f) {
            _manualVadOffsetTargetDbState.value = effectiveOffset
        }
        if (targetCtx != null) {
            prefs(targetCtx).edit()
                .putBoolean(KEY_MANUAL_VAD_OFFSET_ENABLED, enabled)
                .putFloat(KEY_AMBIENT_NOISE_FLOOR_OFFSET_DB, effectiveOffset)
                .apply {
                    if (enabled) {
                        putFloat(KEY_MANUAL_VAD_OFFSET_TARGET_DB, _manualVadOffsetTargetDbState.value)
                    }
                }
                .apply()
            val ds = bindStudioDataStore(targetCtx)
            val savedTargetDb = _manualVadOffsetTargetDbState.value
            settingsIoScope.launch {
                runCatching {
                    ds.edit { preferences ->
                        preferences[MANUAL_VAD_OFFSET_ENABLED_PREF] = enabled
                        preferences[AMBIENT_NOISE_FLOOR_OFFSET_DB_PREF] = effectiveOffset
                        if (enabled) {
                            preferences[MANUAL_VAD_OFFSET_TARGET_DB_PREF] = savedTargetDb
                        }
                    }
                }
            }
        }
        return enabled
    }

    fun getAmbientNoiseFloorOffsetDb(context: Context? = null): Float {
        if (context != null) {
            ensureInitialized(context)
            val sp = prefs(context)
            if (sp.contains(KEY_AMBIENT_NOISE_FLOOR_OFFSET_DB)) {
                val stored = sp.getFloat(
                    KEY_AMBIENT_NOISE_FLOOR_OFFSET_DB,
                    DEFAULT_AMBIENT_NOISE_FLOOR_OFFSET_DB
                ).coerceIn(MIN_AMBIENT_NOISE_FLOOR_OFFSET_DB, MAX_AMBIENT_NOISE_FLOOR_OFFSET_DB)
                _ambientNoiseFloorOffsetDbState.value = if (_manualVadOffsetEnabledState.value) stored else 0f
            }
        }
        return _ambientNoiseFloorOffsetDbState.value
    }

    fun setAmbientNoiseFloorOffsetDb(context: Context?, offsetDb: Float): Float {
        val targetCtx = context?.applicationContext ?: context ?: appContextRef
        if (targetCtx != null) {
            ensureInitialized(targetCtx)
        }
        val clamped = ((offsetDb * 2f).toInt() / 2f).coerceIn(
            MIN_AMBIENT_NOISE_FLOOR_OFFSET_DB,
            MAX_AMBIENT_NOISE_FLOOR_OFFSET_DB
        )
        _ambientNoiseFloorOffsetDbState.value = clamped
        if (clamped > 0f) {
            _manualVadOffsetTargetDbState.value = clamped
        }
        val shouldEnableManual = if (clamped > 0f) true else _manualVadOffsetEnabledState.value
        _manualVadOffsetEnabledState.value = shouldEnableManual
        if (targetCtx != null) {
            LocalSettingsAndVoiceStore.updateAndPersist(targetCtx) { state ->
                state.copy(
                    autoCalibration = state.autoCalibration.copy(
                        ambientNoiseFloorOffsetDb = clamped
                    )
                )
            }
            prefs(targetCtx).edit()
                .putFloat(KEY_AMBIENT_NOISE_FLOOR_OFFSET_DB, clamped)
                .apply {
                    if (clamped > 0f) {
                        putFloat(KEY_MANUAL_VAD_OFFSET_TARGET_DB, clamped)
                    }
                }
                .putBoolean(KEY_MANUAL_VAD_OFFSET_ENABLED, shouldEnableManual)
                .apply()
            val ds = bindStudioDataStore(targetCtx)
            settingsIoScope.launch {
                runCatching {
                    ds.edit { preferences ->
                        preferences[AMBIENT_NOISE_FLOOR_OFFSET_DB_PREF] = clamped
                        if (clamped > 0f) {
                            preferences[MANUAL_VAD_OFFSET_TARGET_DB_PREF] = clamped
                        }
                        preferences[MANUAL_VAD_OFFSET_ENABLED_PREF] = shouldEnableManual
                    }
                }
            }
        }
        return clamped
    }

    fun isAutoSendAfterManualMicDictationEnabled(context: Context? = null): Boolean {
        if (context != null) {
            ensureInitialized(context)
            val sp = prefs(context)
            if (sp.contains(KEY_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION)) {
                _autoSendAfterManualMicDictationState.value = sp.getBoolean(
                    KEY_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION,
                    DEFAULT_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION
                )
            }
        }
        return _autoSendAfterManualMicDictationState.value
    }

    fun setAutoSendAfterManualMicDictationEnabled(context: Context?, enabled: Boolean): Boolean {
        _autoSendAfterManualMicDictationState.value = enabled
        val targetCtx = context?.applicationContext ?: context ?: appContextRef
        if (targetCtx != null) {
            ensureInitialized(targetCtx)
            prefs(targetCtx).edit()
                .putBoolean(KEY_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION, enabled)
                .apply()
            val ds = bindStudioDataStore(targetCtx)
            settingsIoScope.launch {
                runCatching {
                    ds.edit { preferences ->
                        preferences[AUTO_SEND_AFTER_MANUAL_MIC_DICTATION_PREF] = enabled
                    }
                }
            }
        }
        return enabled
    }

    fun isCustomDictationPatternAdaptationEnabled(context: Context? = null): Boolean {
        if (context != null) {
            ensureInitialized(context)
            val sp = prefs(context)
            if (sp.contains(KEY_CUSTOM_DICTATION_PATTERN_ADAPTATION_ENABLED)) {
                _customDictationPatternAdaptationState.value = sp.getBoolean(
                    KEY_CUSTOM_DICTATION_PATTERN_ADAPTATION_ENABLED,
                    DEFAULT_CUSTOM_DICTATION_PATTERN_ADAPTATION_ENABLED
                )
            }
        }
        return _customDictationPatternAdaptationState.value
    }

    fun setCustomDictationPatternAdaptationEnabled(context: Context?, enabled: Boolean): Boolean {
        _customDictationPatternAdaptationState.value = enabled
        val targetCtx = context?.applicationContext ?: context ?: appContextRef
        if (targetCtx != null) {
            ensureInitialized(targetCtx)
            prefs(targetCtx).edit()
                .putBoolean(KEY_CUSTOM_DICTATION_PATTERN_ADAPTATION_ENABLED, enabled)
                .apply()
            val ds = bindStudioDataStore(targetCtx)
            settingsIoScope.launch {
                runCatching {
                    ds.edit { preferences ->
                        preferences[CUSTOM_DICTATION_PATTERN_ADAPTATION_PREF] = enabled
                    }
                }
            }
        }
        return enabled
    }

    fun isChatResponseDazzlerEnabled(context: Context? = null): Boolean {
        if (context != null) {
            ensureInitialized(context)
            val sp = prefs(context)
            if (sp.contains(KEY_CHAT_RESPONSE_DAZZLER_ENABLED)) {
                _chatResponseDazzlerEnabled.value = sp.getBoolean(
                    KEY_CHAT_RESPONSE_DAZZLER_ENABLED,
                    DEFAULT_CHAT_RESPONSE_DAZZLER_ENABLED
                )
            }
        }
        return _chatResponseDazzlerEnabled.value
    }

    fun setChatResponseDazzlerEnabled(context: Context?, enabled: Boolean): Boolean {
        _chatResponseDazzlerEnabled.value = enabled
        val targetCtx = context?.applicationContext ?: context ?: appContextRef
        if (targetCtx != null) {
            ensureInitialized(targetCtx)
            prefs(targetCtx).edit()
                .putBoolean(KEY_CHAT_RESPONSE_DAZZLER_ENABLED, enabled)
                .apply()
            val ds = bindStudioDataStore(targetCtx)
            settingsIoScope.launch {
                runCatching {
                    ds.edit { preferences ->
                        preferences[CHAT_RESPONSE_DAZZLER_ENABLED_PREF] = enabled
                    }
                }
            }
        }
        return enabled
    }

    fun getChatResponseDazzlerIntensity(context: Context? = null): DazzlerWaveIntensity {
        if (context != null) {
            ensureInitialized(context)
            val sp = prefs(context)
            if (sp.contains(KEY_CHAT_RESPONSE_DAZZLER_INTENSITY)) {
                _chatResponseDazzlerIntensity.value = DazzlerWaveIntensity.fromName(
                    sp.getString(KEY_CHAT_RESPONSE_DAZZLER_INTENSITY, DazzlerWaveIntensity.SUBTLE.name)
                )
            }
        }
        return _chatResponseDazzlerIntensity.value
    }

    fun setChatResponseDazzlerIntensity(
        context: Context?,
        intensity: DazzlerWaveIntensity
    ): DazzlerWaveIntensity {
        _chatResponseDazzlerIntensity.value = intensity
        val targetCtx = context?.applicationContext ?: context ?: appContextRef
        if (targetCtx != null) {
            ensureInitialized(targetCtx)
            prefs(targetCtx).edit()
                .putString(KEY_CHAT_RESPONSE_DAZZLER_INTENSITY, intensity.name)
                .apply()
            val ds = bindStudioDataStore(targetCtx)
            settingsIoScope.launch {
                runCatching {
                    ds.edit { preferences ->
                        preferences[CHAT_RESPONSE_DAZZLER_INTENSITY_PREF] = intensity.name
                    }
                }
            }
        }
        return intensity
    }

    fun isChatResponseDazzlerHapticEnabled(context: Context? = null): Boolean {
        if (context != null) {
            ensureInitialized(context)
            val sp = prefs(context)
            if (sp.contains(KEY_CHAT_RESPONSE_DAZZLER_HAPTIC_ENABLED)) {
                _chatResponseDazzlerHapticEnabled.value = sp.getBoolean(
                    KEY_CHAT_RESPONSE_DAZZLER_HAPTIC_ENABLED,
                    DEFAULT_CHAT_RESPONSE_DAZZLER_HAPTIC_ENABLED
                )
            }
        }
        return _chatResponseDazzlerHapticEnabled.value
    }

    fun setChatResponseDazzlerHapticEnabled(context: Context?, enabled: Boolean): Boolean {
        _chatResponseDazzlerHapticEnabled.value = enabled
        val targetCtx = context?.applicationContext ?: context ?: appContextRef
        if (targetCtx != null) {
            ensureInitialized(targetCtx)
            prefs(targetCtx).edit()
                .putBoolean(KEY_CHAT_RESPONSE_DAZZLER_HAPTIC_ENABLED, enabled)
                .apply()
            val ds = bindStudioDataStore(targetCtx)
            settingsIoScope.launch {
                runCatching {
                    ds.edit { preferences ->
                        preferences[CHAT_RESPONSE_DAZZLER_HAPTIC_ENABLED_PREF] = enabled
                    }
                }
            }
        }
        return enabled
    }

    fun getVoiceResponseDelayMs(context: Context? = null): Long {
        if (context != null) {
            ensureInitialized(context)
            val sp = prefs(context)
            if (sp.contains(KEY_VOICE_RESPONSE_DELAY_MS)) {
                _voiceResponseDelayMs.value = sp.getLong(
                    KEY_VOICE_RESPONSE_DELAY_MS,
                    DEFAULT_VOICE_RESPONSE_DELAY_MS
                ).coerceIn(MIN_VOICE_RESPONSE_DELAY_MS, MAX_VOICE_RESPONSE_DELAY_MS)
            }
        }
        return _voiceResponseDelayMs.value
    }

    fun setVoiceResponseDelayMs(context: Context?, delayMs: Long): Long {
        val clamped = delayMs.coerceIn(MIN_VOICE_RESPONSE_DELAY_MS, MAX_VOICE_RESPONSE_DELAY_MS)
        _voiceResponseDelayMs.value = clamped
        val targetCtx = context?.applicationContext ?: context ?: appContextRef
        if (targetCtx != null) {
            ensureInitialized(targetCtx)
            prefs(targetCtx).edit()
                .putLong(KEY_VOICE_RESPONSE_DELAY_MS, clamped)
                .apply()
            val ds = bindStudioDataStore(targetCtx)
            settingsIoScope.launch {
                runCatching {
                    ds.edit { preferences ->
                        preferences[VOICE_RESPONSE_DELAY_MS_PREF] = clamped
                    }
                }
            }
        }
        return clamped
    }

    fun observeVoiceResponseDelayMs(context: Context): Flow<Long> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val raw = preferences[VOICE_RESPONSE_DELAY_MS_PREF]
                    ?: prefs(context).takeIf { it.contains(KEY_VOICE_RESPONSE_DELAY_MS) }
                        ?.getLong(KEY_VOICE_RESPONSE_DELAY_MS, DEFAULT_VOICE_RESPONSE_DELAY_MS)
                    ?: DEFAULT_VOICE_RESPONSE_DELAY_MS
                val clamped = raw.coerceIn(MIN_VOICE_RESPONSE_DELAY_MS, MAX_VOICE_RESPONSE_DELAY_MS)
                _voiceResponseDelayMs.value = clamped
                clamped
            }
            .distinctUntilChanged()
    }

    fun isSilentDebugOverlayEnabled(context: Context? = null): Boolean {
        if (context != null) {
            ensureInitialized(context)
            val sp = prefs(context)
            if (sp.contains(KEY_SILENT_DEBUG_OVERLAY_ENABLED)) {
                _silentDebugOverlayEnabled.value = sp.getBoolean(
                    KEY_SILENT_DEBUG_OVERLAY_ENABLED,
                    DEFAULT_SILENT_DEBUG_OVERLAY_ENABLED
                )
            }
        }
        return _silentDebugOverlayEnabled.value
    }

    fun setSilentDebugOverlayEnabled(context: Context?, enabled: Boolean): Boolean {
        _silentDebugOverlayEnabled.value = enabled
        val targetCtx = context?.applicationContext ?: context ?: appContextRef
        if (targetCtx != null) {
            ensureInitialized(targetCtx)
            prefs(targetCtx).edit()
                .putBoolean(KEY_SILENT_DEBUG_OVERLAY_ENABLED, enabled)
                .apply()
            val ds = bindStudioDataStore(targetCtx)
            settingsIoScope.launch {
                runCatching {
                    ds.edit { preferences ->
                        preferences[SILENT_DEBUG_OVERLAY_ENABLED_PREF] = enabled
                    }
                }
            }
        }
        return enabled
    }

    fun observeSilentDebugOverlayEnabled(context: Context): Flow<Boolean> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val resolved = preferences[SILENT_DEBUG_OVERLAY_ENABLED_PREF]
                    ?: prefs(context).takeIf { it.contains(KEY_SILENT_DEBUG_OVERLAY_ENABLED) }
                        ?.getBoolean(KEY_SILENT_DEBUG_OVERLAY_ENABLED, DEFAULT_SILENT_DEBUG_OVERLAY_ENABLED)
                    ?: DEFAULT_SILENT_DEBUG_OVERLAY_ENABLED
                _silentDebugOverlayEnabled.value = resolved
                resolved
            }
            .distinctUntilChanged()
    }

    fun setSilentDebugHudNormalizedPosition(context: Context?, normX: Float, normY: Float) {
        val clampedX = normX.coerceIn(0f, 1f)
        val clampedY = normY.coerceIn(0f, 1f)
        _silentDebugHudNormX.value = clampedX
        _silentDebugHudNormY.value = clampedY
        val targetCtx = context?.applicationContext ?: context ?: appContextRef
        if (targetCtx != null) {
            ensureInitialized(targetCtx)
            prefs(targetCtx).edit()
                .putFloat(KEY_SILENT_DEBUG_HUD_NORM_X, clampedX)
                .putFloat(KEY_SILENT_DEBUG_HUD_NORM_Y, clampedY)
                .apply()
        }
    }

    fun isOfflineVoiceSynthesisModeEnabled(context: Context? = null): Boolean {
        if (context != null) {
            ensureInitialized(context)
            val sp = prefs(context)
            if (sp.contains(KEY_OFFLINE_VOICE_SYNTHESIS_MODE)) {
                _offlineVoiceSynthesisModeEnabled.value = sp.getBoolean(
                    KEY_OFFLINE_VOICE_SYNTHESIS_MODE,
                    DEFAULT_OFFLINE_VOICE_SYNTHESIS_MODE
                )
            }
        }
        return _offlineVoiceSynthesisModeEnabled.value
    }

    fun setOfflineVoiceSynthesisModeEnabled(context: Context?, enabled: Boolean): Boolean {
        _offlineVoiceSynthesisModeEnabled.value = enabled
        val targetCtx = context?.applicationContext ?: context ?: appContextRef
        if (targetCtx != null) {
            ensureInitialized(targetCtx)
            prefs(targetCtx).edit()
                .putBoolean(KEY_OFFLINE_VOICE_SYNTHESIS_MODE, enabled)
                .apply()
            val ds = bindStudioDataStore(targetCtx)
            settingsIoScope.launch {
                runCatching {
                    ds.edit { preferences ->
                        preferences[OFFLINE_VOICE_SYNTHESIS_MODE_PREF] = enabled
                    }
                }
            }
        }
        return enabled
    }

    fun observeOfflineVoiceSynthesisModeEnabled(context: Context): Flow<Boolean> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val resolved = preferences[OFFLINE_VOICE_SYNTHESIS_MODE_PREF]
                    ?: prefs(context).takeIf { it.contains(KEY_OFFLINE_VOICE_SYNTHESIS_MODE) }
                        ?.getBoolean(KEY_OFFLINE_VOICE_SYNTHESIS_MODE, DEFAULT_OFFLINE_VOICE_SYNTHESIS_MODE)
                    ?: DEFAULT_OFFLINE_VOICE_SYNTHESIS_MODE
                _offlineVoiceSynthesisModeEnabled.value = resolved
                resolved
            }
            .distinctUntilChanged()
    }

    private val BACKUP_RETENTION_DAYS_PREF = intPreferencesKey(KEY_BACKUP_RETENTION_DAYS)

    fun observeBackupRetentionDays(context: Context): Flow<Int> {
        val dataStore = bindStudioDataStore(context)
        return dataStore.data
            .catch { emit(emptyPreferences()) }
            .map { preferences ->
                val resolved = preferences[BACKUP_RETENTION_DAYS_PREF]
                    ?: prefs(context).takeIf { it.contains(KEY_BACKUP_RETENTION_DAYS) }
                        ?.getInt(KEY_BACKUP_RETENTION_DAYS, DEFAULT_BACKUP_RETENTION_DAYS)
                    ?: DEFAULT_BACKUP_RETENTION_DAYS
                resolved.coerceIn(7, 90)
            }
            .distinctUntilChanged()
    }

    suspend fun setBackupRetentionDays(context: Context, days: Int) {
        val clamped = days.coerceIn(7, 90)
        try {
            val dataStore = bindStudioDataStore(context)
            dataStore.edit { preferences ->
                preferences[BACKUP_RETENTION_DAYS_PREF] = clamped
            }
            prefs(context).edit().putInt(KEY_BACKUP_RETENTION_DAYS, clamped).apply()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set backup retention days: ${e.message}")
        }
    }

    /**
     * Resets application settings, voice/audio preferences, theme/haptics, acoustic calibration,
     * and saved Google/Firebase auth tokens back to factory defaults while strictly preserving
     * Room SQLite chats (`AppDatabase` v29), `pinned_turns.json`, `KEY_PINNED_MESSAGE_IDS`,
     * chat categories/favorites/pins, and on-device `filesDir` workspace/attachment/export files.
     */
    suspend fun resetSettingsToDefaultsPreservingChatsAndPins(context: Context) {
        val appCtx = context.applicationContext ?: context
        ensureInitialized(appCtx)
        val dataStore = bindStudioDataStore(appCtx)

        val settingsKeysToRemove = listOf(
            KEY_CONTEXTUAL_ROUTING_ENABLED,
            KEY_PROMPT_FAVORITES_ON_GENERAL_WAKE,
            KEY_LOW_POWER_MODE_ENABLED,
            KEY_SCREEN_OFF_BATTERY_SAVER_ENABLED,
            KEY_OFFLINE_QUEST_QUEUEING_ENABLED,
            KEY_CUSTOM_WAKE_WORD_PHRASE,
            KEY_CUSTOM_WAKE_WORD_SENSITIVITY,
            KEY_ACTIVE_LOCATION_PROFILE,
            KEY_QUIET_MODE_ENABLED,
            KEY_CONTEXT_TRIGGER_RULES,
            KEY_ADVENTURE_STEALTH_MODE,
            KEY_GEMINI_MODEL_TIER,
            KEY_GEMINI_PROCESSING_MODE,
            KEY_USE_GOOGLE_SEARCH,
            KEY_USE_GOOGLE_MAPS,
            KEY_ASSISTANT_VOICE_ENABLED,
            KEY_ASSISTANT_VOICE_VOLUME,
            KEY_USER_TURN_BUFFER_LIMIT,
            KEY_MAX_BUFFER_TURNS,
            KEY_REQUIRE_STARTUP_LOCK,
            KEY_REQUIRE_VAULT_LOCK,
            KEY_NEXUS_OVERLAY_MODE,
            KEY_NEXUS_WINDOW_NORM_X,
            KEY_NEXUS_WINDOW_NORM_Y,
            KEY_NEXUS_TAB_VISIBLE,
            KEY_NEXUS_QUICK_BAR_VISIBLE,
            KEY_NEXUS_QUICK_BAR_COLLAPSED,
            KEY_NEXUS_EDGE_TAB_NORM_Y,
            KEY_CATEGORIES_EDGE_TAB_NORM_Y,
            KEY_CHAT_TEXT_SIZE_MODE,
            KEY_CHAT_PROFILE_TAB_VISIBLE,
            KEY_CHAT_PROFILE_TAB_PINNED,
            KEY_CHAT_PROFILE_AUTO_HIDE_ENABLED,
            KEY_NOTIFICATION_DELIVERY_MODE,
            KEY_ADAPTIVE_SAMPLING_MODE,
            KEY_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD,
            KEY_SMART_BATTERY_SAVER_ENABLED,
            KEY_AGGRESSIVE_BACKGROUND_SAMPLING_ENABLED,
            KEY_ADAPTIVE_BACKGROUND_SAMPLING_PAUSED,
            KEY_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT,
            KEY_DAILY_BATTERY_DRAIN_THRESHOLD_PCT,
            KEY_SOFT_POWER_THRESHOLD_NOTIFICATION_ENABLED,
            KEY_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT,
            KEY_LISTENING_WAVEFORM_THEME,
            KEY_POST_WAKE_LISTENING_TIMEOUT_SEC,
            KEY_PROXIMITY_GESTURE_MUTE_ENABLED,
            KEY_LOCAL_STUDIO_STORAGE_LIMIT_MB,
            KEY_STUDIO_DRIVE_UPLOAD_WIFI_ONLY,
            KEY_STUDIO_LIFECYCLE_LOGGING_ENABLED,
            KEY_CRASHLYTICS_COLLECTION_ENABLED,
            KEY_CRASHLYTICS_VERBOSE_VOICE_LOGS_ENABLED,
            KEY_WAKE_WORD_SENSITIVITY_THRESHOLD,
            KEY_WAKE_WORD_ENVIRONMENT_PRESET,
            KEY_AMBIENT_NOISE_FLOOR_OFFSET_DB,
            KEY_MANUAL_VAD_OFFSET_ENABLED,
            KEY_MANUAL_VAD_OFFSET_TARGET_DB,
            KEY_DICTATION_SILENCE_THRESHOLD_SEC,
            KEY_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION,
            KEY_CUSTOM_DICTATION_PATTERN_ADAPTATION_ENABLED,
            KEY_CHAT_RESPONSE_DAZZLER_ENABLED,
            KEY_CHAT_RESPONSE_DAZZLER_INTENSITY,
            KEY_CHAT_RESPONSE_DAZZLER_HAPTIC_ENABLED,
            KEY_VOICE_RESPONSE_DELAY_MS,
            KEY_SILENT_DEBUG_OVERLAY_ENABLED,
            KEY_SILENT_DEBUG_HUD_NORM_X,
            KEY_SILENT_DEBUG_HUD_NORM_Y,
            KEY_APP_COLOR_PALETTE,
            KEY_APP_THEME_MODE,
            KEY_HANDS_FREE_PILL_NORM_X,
            KEY_HANDS_FREE_PILL_NORM_Y,
            KEY_SYNC_STATUS_PILL_NORM_X,
            KEY_SYNC_STATUS_PILL_NORM_Y,
            KEY_WS_BRIDGE_PILL_NORM_X,
            KEY_WS_BRIDGE_PILL_NORM_Y,
            KEY_PREFER_BUILT_IN_MIC,
            KEY_SELECTED_TTS_ENGINE,
            KEY_SELECTED_TTS_VOICE_NAME,
            KEY_WAKE_WORD_DETECTED_HAPTIC_ENABLED,
            KEY_SYSTEM_ERROR_HAPTIC_ENABLED,
            KEY_ZIP_IMPORT_CLOUD_UPLOAD_ENABLED,
            KEY_TTS_ENGINE_SWITCH_HAPTIC_ENABLED,
            KEY_SELECTED_ORION_VOICE_PERSONA,
            KEY_TTS_SENTIMENT_HAPTIC_ENABLED,
            KEY_TTS_SENTIMENT_HAPTIC_SCALE,
            KEY_TTS_SPEECH_RATE,
            KEY_TTS_SPEECH_PITCH,
            KEY_OFFLINE_VOICE_SYNTHESIS_MODE,
            KEY_BACKUP_RETENTION_DAYS,
            KEY_ASSISTANT_SPEAKING_HAPTIC_ENABLED,
            KEY_BACKGROUND_SYNC_THROTTLE_ENABLED,
            KEY_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT,
            KEY_MANUAL_LOW_BATTERY_SYNC_OVERRIDE,
            KEY_GEMINI_NANO_VOICE_LANGUAGE_TAG,
            KEY_ADAPTIVE_SYNC_ENABLED,
            KEY_ADAPTIVE_SYNC_AUTO_RESET_ERROR,
            KEY_AUTO_RESET_OVERRIDE_ON_LOW_BATTERY,
            KEY_TTS_VOLUME_BOOST_ENABLED,
            KEY_BACKGROUND_CHARGING_FLUSH_ENABLED,
            KEY_BACKGROUND_CHARGING_FLUSH_WIFI_ONLY,
            KEY_ADAPTIVE_SYNC_RESET_PILL_ENABLED,
            KEY_ADAPTIVE_SYNC_RESET_PILL_NORM_X,
            KEY_ADAPTIVE_SYNC_RESET_PILL_NORM_Y,
            "voice_engine_mode",
            "selected_voice",
            "app_theme"
        )

        synchronized(this) {
            prefs(appCtx).edit().apply {
                settingsKeysToRemove.forEach { remove(it) }
            }.apply()

            appCtx.getSharedPreferences("gemini_wake_prefs", Context.MODE_PRIVATE)
                .edit()
                .remove("app_theme")
                .apply()

            _contextualRoutingEnabled.value = true
            _promptFavoritesOnWake.value = false
            _lowPowerModeEnabled.value = false
            _screenOffBatterySaverEnabled.value = false
            _offlineQuestQueueingEnabled.value = false
            _customWakeWordPhrase.value = DEFAULT_CUSTOM_WAKE_WORD_PHRASE
            _customWakeWordSensitivity.value = DEFAULT_CUSTOM_WAKE_WORD_SENSITIVITY
            _activeLocationProfile.value = ContextLocationProfile.AUTO_DETECT
            _quietModeEnabled.value = false
            _contextTriggerRules.value = emptyMap()
            _isStealthMode.value = false
            _geminiModelTier.value = GeminiModelTier.STANDARD
            _geminiProcessingMode.value = GeminiProcessingMode.ONLINE
            _useGoogleSearch.value = false
            _useGoogleMaps.value = false
            _assistantVoiceEnabled.value = true
            _assistantVoiceVolume.value = 1.0f
            _userTurnBufferLimit.value = DEFAULT_USER_TURN_BUFFER_LIMIT
            _maxBufferTurnsState.value = DEFAULT_MAX_BUFFER_TURNS
            _requireStartupLock.value = false
            _requireVaultLock.value = false
            _nexusOverlayMode.value = DEFAULT_NEXUS_OVERLAY_MODE
            _nexusWindowNormX.value = 0.04f
            _nexusWindowNormY.value = 0.14f
            _nexusTabVisible.value = DEFAULT_NEXUS_TAB_VISIBLE
            _nexusEdgeTabNormY.value = DEFAULT_NEXUS_EDGE_TAB_NORM_Y
            _categoriesEdgeTabNormY.value = DEFAULT_CATEGORIES_EDGE_TAB_NORM_Y
            _nexusQuickBarVisible.value = DEFAULT_NEXUS_QUICK_BAR_VISIBLE
            _nexusQuickBarCollapsed.value = DEFAULT_NEXUS_QUICK_BAR_COLLAPSED
            _chatTextSizeMode.value = ChatTextSizeMode.COMPACT
            _chatProfileTabVisible.value = DEFAULT_CHAT_PROFILE_TAB_VISIBLE
            _chatProfileTabPinned.value = DEFAULT_CHAT_PROFILE_TAB_PINNED
            _chatProfileAutoHideEnabled.value = DEFAULT_CHAT_PROFILE_AUTO_HIDE_ENABLED
            _notificationDeliveryMode.value = NotificationDeliveryMode.AUDIBLE
            _crashlyticsCollectionEnabled.value = DEFAULT_CRASHLYTICS_COLLECTION_ENABLED
            _crashlyticsVerboseVoiceLogsEnabled.value = DEFAULT_CRASHLYTICS_VERBOSE_VOICE_LOGS_ENABLED
            _localStudioStorageLimitMbState.value = DEFAULT_LOCAL_STUDIO_STORAGE_LIMIT_MB
            _studioDriveUploadWifiOnlyState.value = DEFAULT_STUDIO_DRIVE_UPLOAD_WIFI_ONLY
            _studioLifecycleLoggingEnabledState.value = DEFAULT_STUDIO_LIFECYCLE_LOGGING_ENABLED
            _wakeWordSensitivityThresholdState.value = DEFAULT_WAKE_WORD_SENSITIVITY_THRESHOLD
            _wakeWordEnvironmentPresetState.value = WakeWordEnvironmentPreset.RELAXED_FAR_FIELD
            _ambientNoiseFloorOffsetDbState.value = DEFAULT_AMBIENT_NOISE_FLOOR_OFFSET_DB
            _manualVadOffsetEnabledState.value = DEFAULT_MANUAL_VAD_OFFSET_ENABLED
            _manualVadOffsetTargetDbState.value = DEFAULT_MANUAL_VAD_OFFSET_TARGET_DB
            _dictationSilenceThresholdSecState.value = DEFAULT_DICTATION_SILENCE_THRESHOLD_SEC
            _autoSendAfterManualMicDictationState.value = DEFAULT_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION
            _customDictationPatternAdaptationState.value = DEFAULT_CUSTOM_DICTATION_PATTERN_ADAPTATION_ENABLED
            _chatResponseDazzlerEnabled.value = DEFAULT_CHAT_RESPONSE_DAZZLER_ENABLED
            _chatResponseDazzlerIntensity.value = DazzlerWaveIntensity.SUBTLE
            _chatResponseDazzlerHapticEnabled.value = DEFAULT_CHAT_RESPONSE_DAZZLER_HAPTIC_ENABLED
            _voiceResponseDelayMs.value = DEFAULT_VOICE_RESPONSE_DELAY_MS
            _silentDebugOverlayEnabled.value = DEFAULT_SILENT_DEBUG_OVERLAY_ENABLED
            _silentDebugHudNormX.value = DEFAULT_SILENT_DEBUG_HUD_NORM_X
            _silentDebugHudNormY.value = DEFAULT_SILENT_DEBUG_HUD_NORM_Y
            _appColorPaletteState.value = com.example.ui.theme.AppColorPalette.HUNTER_GREEN_YELLOW_BLUE
            _globalAppThemeState.value = com.example.ui.theme.AppTheme.SYSTEM
            _handsFreePillNormX.value = DEFAULT_HANDS_FREE_PILL_NORM_X
            _handsFreePillNormY.value = DEFAULT_HANDS_FREE_PILL_NORM_Y
            _syncStatusPillNormX.value = DEFAULT_SYNC_STATUS_PILL_NORM_X
            _syncStatusPillNormY.value = DEFAULT_SYNC_STATUS_PILL_NORM_Y
            _wsBridgePillNormX.value = DEFAULT_WS_BRIDGE_PILL_NORM_X
            _wsBridgePillNormY.value = DEFAULT_WS_BRIDGE_PILL_NORM_Y
            _preferBuiltInMic.value = DEFAULT_PREFER_BUILT_IN_MIC
            _selectedTtsEngine.value = DEFAULT_SELECTED_TTS_ENGINE
            _selectedTtsVoiceName.value = DEFAULT_SELECTED_TTS_VOICE_NAME
            _wakeWordDetectedHapticEnabled.value = DEFAULT_WAKE_WORD_DETECTED_HAPTIC_ENABLED
            _systemErrorHapticEnabled.value = DEFAULT_SYSTEM_ERROR_HAPTIC_ENABLED
            _zipImportCloudUploadEnabled.value = false
            _ttsEngineSwitchHapticEnabled.value = DEFAULT_TTS_ENGINE_SWITCH_HAPTIC_ENABLED
            _selectedOrionVoicePersona.value = DEFAULT_SELECTED_ORION_VOICE_PERSONA
            _ttsSentimentHapticEnabled.value = DEFAULT_TTS_SENTIMENT_HAPTIC_ENABLED
            _ttsSentimentHapticScale.value = DEFAULT_TTS_SENTIMENT_HAPTIC_SCALE
            _ttsSpeechRate.value = DEFAULT_TTS_SPEECH_RATE
            _ttsSpeechPitch.value = DEFAULT_TTS_SPEECH_PITCH
            _offlineVoiceSynthesisModeEnabled.value = DEFAULT_OFFLINE_VOICE_SYNTHESIS_MODE
            _assistantSpeakingHapticEnabled.value = DEFAULT_ASSISTANT_SPEAKING_HAPTIC_ENABLED
            _backgroundSyncThrottleEnabled.value = DEFAULT_BACKGROUND_SYNC_THROTTLE_ENABLED
            _backgroundSyncBatteryThresholdPct.value = DEFAULT_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT
            _manualLowBatterySyncOverride.value = DEFAULT_MANUAL_LOW_BATTERY_SYNC_OVERRIDE
            _geminiNanoVoiceLanguageTag.value = DEFAULT_GEMINI_NANO_VOICE_LANGUAGE_TAG
            _adaptiveSyncEnabled.value = DEFAULT_ADAPTIVE_SYNC_ENABLED
            _adaptiveSyncAutoResetErrorEnabled.value = DEFAULT_ADAPTIVE_SYNC_AUTO_RESET_ERROR
            _autoResetOverrideOnLowBatteryEnabled.value = DEFAULT_AUTO_RESET_OVERRIDE_ON_LOW_BATTERY
            _ttsVolumeBoostEnabled.value = DEFAULT_TTS_VOLUME_BOOST_ENABLED
            _backgroundChargingFlushEnabled.value = DEFAULT_BACKGROUND_CHARGING_FLUSH_ENABLED
            _backgroundChargingFlushWifiOnly.value = DEFAULT_BACKGROUND_CHARGING_FLUSH_WIFI_ONLY
            _adaptiveSyncResetPillEnabled.value = DEFAULT_ADAPTIVE_SYNC_RESET_PILL_ENABLED
            _adaptiveSyncResetPillNormX.value = DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X
            _adaptiveSyncResetPillNormY.value = DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y
            _adaptiveSamplingModeState.value = AdaptiveSamplingMode.BALANCED_ADAPTIVE
            _adaptiveBackgroundSensitivityThresholdState.value = DEFAULT_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD
            _smartBatterySaverEnabledState.value = DEFAULT_SMART_BATTERY_SAVER_ENABLED
            _aggressiveBackgroundSamplingEnabledState.value = DEFAULT_AGGRESSIVE_BACKGROUND_SAMPLING_ENABLED
            _adaptiveBackgroundSamplingPausedState.value = DEFAULT_ADAPTIVE_BACKGROUND_SAMPLING_PAUSED
            _sixHourBatteryAlertThresholdPctState.value = DEFAULT_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT
            _dailyBatteryDrainThresholdPctState.value = DEFAULT_DAILY_BATTERY_DRAIN_THRESHOLD_PCT
            _softPowerThresholdNotificationEnabledState.value = DEFAULT_SOFT_POWER_THRESHOLD_NOTIFICATION_ENABLED
            _softPowerNotificationThresholdPctState.value = DEFAULT_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT
            _listeningWaveformThemeState.value = ListeningWaveformTheme.HARMONIC_BARS
            _postWakeListeningTimeoutSecState.value = DEFAULT_POST_WAKE_LISTENING_TIMEOUT_SEC
            _proximityGestureMuteEnabledState.value = DEFAULT_PROXIMITY_GESTURE_MUTE_ENABLED
        }

        runCatching {
            kotlinx.coroutines.withTimeoutOrNull(1500L) {
                dataStore.edit { preferences ->
                    listOf(
                        LOCAL_STUDIO_STORAGE_LIMIT_MB,
                        STUDIO_DRIVE_UPLOAD_WIFI_ONLY,
                        STUDIO_LIFECYCLE_LOGGING_ENABLED,
                        MAX_BUFFER_TURNS_PREF,
                        WAKE_SENSITIVITY_THRESHOLD_PREF,
                        WAKE_ENV_PRESET_PREF,
                        AMBIENT_NOISE_FLOOR_OFFSET_DB_PREF,
                        MANUAL_VAD_OFFSET_ENABLED_PREF,
                        MANUAL_VAD_OFFSET_TARGET_DB_PREF,
                        DICTATION_SILENCE_THRESHOLD_SEC_PREF,
                        AUTO_SEND_AFTER_MANUAL_MIC_DICTATION_PREF,
                        CUSTOM_DICTATION_PATTERN_ADAPTATION_PREF,
                        CHAT_RESPONSE_DAZZLER_ENABLED_PREF,
                        CHAT_RESPONSE_DAZZLER_INTENSITY_PREF,
                        CHAT_RESPONSE_DAZZLER_HAPTIC_ENABLED_PREF,
                        VOICE_RESPONSE_DELAY_MS_PREF,
                        SILENT_DEBUG_OVERLAY_ENABLED_PREF,
                        HANDS_FREE_PILL_NORM_X_PREF,
                        HANDS_FREE_PILL_NORM_Y_PREF,
                        SYNC_STATUS_PILL_NORM_X_PREF,
                        SYNC_STATUS_PILL_NORM_Y_PREF,
                        WS_BRIDGE_PILL_NORM_X_PREF,
                        WS_BRIDGE_PILL_NORM_Y_PREF,
                        PREFER_BUILT_IN_MIC_PREF,
                        SELECTED_TTS_ENGINE_PREF,
                        SELECTED_TTS_VOICE_NAME_PREF,
                        WAKE_WORD_DETECTED_HAPTIC_ENABLED_PREF,
                        TTS_ENGINE_SWITCH_HAPTIC_ENABLED_PREF,
                        SELECTED_ORION_VOICE_PERSONA_PREF,
                        TTS_SENTIMENT_HAPTIC_ENABLED_PREF,
                        TTS_SENTIMENT_HAPTIC_SCALE_PREF,
                        TTS_SPEECH_RATE_PREF,
                        TTS_SPEECH_PITCH_PREF,
                        OFFLINE_VOICE_SYNTHESIS_MODE_PREF,
                        SYSTEM_ERROR_HAPTIC_ENABLED_PREF,
                        ZIP_IMPORT_CLOUD_UPLOAD_ENABLED_PREF,
                        BACKUP_RETENTION_DAYS_PREF,
                        ADAPTIVE_SYNC_RESET_PILL_ENABLED_PREF,
                        ADAPTIVE_SYNC_RESET_PILL_NORM_X_PREF,
                        ADAPTIVE_SYNC_RESET_PILL_NORM_Y_PREF
                    ).forEach { preferences.remove(it) }
                }
            }
        }

        runCatching { LocalSettingsAndVoiceStore.resetToDefaults(appCtx) }
        runCatching { com.example.profile.HardwareProfileOptimizerAndSyncManager.resetCalibrationHistoryAndBlacklist(appCtx) }
        runCatching { WakeWordDataStoreManager.resetCalibrationAndSensitivitySettingsToDefaults(appCtx) }
        runCatching { com.example.ui.theme.ThemePreferenceRepository.resetToDefaults(appCtx) }
        runCatching { com.example.haptics.HapticLightPreferenceRepository.resetToDefaults(appCtx) }

        com.example.voice.AudioStateMediator.setTtsVolumeBoostEnabled(
            enabled = DEFAULT_TTS_VOLUME_BOOST_ENABLED,
            source = "factory_settings_reset"
        )
        com.example.voice.AudioStateMediator.setBaseTtsOutputVolume(
            volume = 1.0f,
            source = "factory_settings_reset"
        )
        com.example.ai.GeminiRepository.onModelTierUpdated(GeminiModelTier.STANDARD)
        com.example.ai.GeminiRepository.onProcessingModeUpdated(GeminiProcessingMode.ONLINE)
        com.example.security.VaultSessionManager.initializeBootPosture(
            requireStartupLock = false,
            requireVaultLock = false
        )
        com.example.voice.WakeWordVoiceService.setAdaptiveSamplingMode(AdaptiveSamplingMode.BALANCED_ADAPTIVE, appCtx)
        com.example.voice.WakeWordVoiceService.setAdaptiveBackgroundSensitivityThreshold(
            DEFAULT_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD,
            appCtx
        )
        com.example.voice.WakeWordVoiceService.setAggressiveBackgroundSamplingEnabled(
            DEFAULT_AGGRESSIVE_BACKGROUND_SAMPLING_ENABLED,
            appCtx
        )
        com.example.voice.WakeWordVoiceService.setAdaptiveBackgroundSamplingPaused(
            DEFAULT_ADAPTIVE_BACKGROUND_SAMPLING_PAUSED,
            appCtx
        )
        runCatching {
            com.example.ui.auth.AuthRepository.signOut(appCtx, clearCredentialState = true)
        }
    }
}

/**
 * Mutually exclusive Gemini model intelligence tier selectable in Settings and Home screens:
 * - [STANDARD]: Gemini 3.8 Flash (`gemini-3.8-flash`) - Default
 * - [LOW_LATENCY]: Gemini 3.5 Flash-Lite (`gemini-3.5-flash-lite`)
 * - [HIGH_THINKING]: Gemini 4 Argon (`gemini-4-argon`)
 */
enum class GeminiModelTier(
    val displayLabel: String,
    val shortBadge: String,
    val description: String,
    val modelName: String
) {
    STANDARD(
        displayLabel = "Gemini 3.8 Flash (Default)",
        shortBadge = "3.8 Flash",
        description = "Default balanced intelligence for everyday chat, voice & multimodal tasks",
        modelName = "gemini-3.8-flash"
    ),
    LOW_LATENCY(
        displayLabel = "Gemini 3.5 Flash-Lite",
        shortBadge = "3.5 Flash-Lite",
        description = "Ultra-fast low-latency responses for real-time chat and rapid voice turns",
        modelName = "gemini-3.5-flash-lite"
    ),
    HIGH_THINKING(
        displayLabel = "Gemini 4 Argon",
        shortBadge = "4 Argon",
        description = "Deep thinking, complex reasoning, code generation, and advanced analysis",
        modelName = "gemini-4-argon"
    );

    companion object {
        fun fromNameOrLabel(raw: String?): GeminiModelTier {
            if (raw.isNullOrBlank()) return STANDARD
            val normalized = raw.trim()
            if (normalized.contains("1.5", ignoreCase = true) ||
                normalized.contains("2.5", ignoreCase = true)
            ) {
                return STANDARD
            }
            return entries.firstOrNull {
                it.name.equals(normalized, ignoreCase = true) ||
                    it.displayLabel.equals(normalized, ignoreCase = true) ||
                    it.shortBadge.equals(normalized, ignoreCase = true) ||
                    it.modelName.equals(normalized, ignoreCase = true)
            } ?: when {
                normalized.contains("argon", ignoreCase = true) ||
                    normalized.contains("4", ignoreCase = true) ||
                    normalized.contains("think", ignoreCase = true) ||
                    normalized.contains("high", ignoreCase = true) -> HIGH_THINKING
                normalized.contains("lite", ignoreCase = true) ||
                    normalized.contains("3.5", ignoreCase = true) ||
                    normalized.contains("low", ignoreCase = true) ||
                    normalized.contains("latency", ignoreCase = true) ||
                    normalized.contains("fast", ignoreCase = true) -> LOW_LATENCY
                else -> STANDARD
            }
        }

        fun fromName(raw: String?): GeminiModelTier = fromNameOrLabel(raw)
    }
}

/**
 * Mutually exclusive Gemini processing mode selectable via quick-access toggles in Settings and HomeScreen:
 * - [ONLINE]: Live Cloud Gemini inference, Firebase AI Logic, web grounding, and Orion neural voice
 * - [OFFLINE]: Zero-network local on-device processing using conversation context, local math & trained vocabulary
 */
enum class GeminiProcessingMode(
    val displayLabel: String,
    val shortLabel: String,
    val statusBadge: String,
    val description: String
) {
    ONLINE(
        displayLabel = "Online Cloud Processing",
        shortLabel = "Online",
        statusBadge = "Cloud AI",
        description = "Routes prompts to live cloud Gemini models with web search, Drive tools & Orion voice"
    ),
    OFFLINE(
        displayLabel = "Offline On-Device Processing",
        shortLabel = "Offline",
        statusBadge = "On-Device",
        description = "Processes prompts strictly locally on-device with zero outbound cloud calls"
    );

    companion object {
        fun fromName(raw: String?): GeminiProcessingMode {
            if (raw.isNullOrBlank()) return ONLINE
            val normalized = raw.trim()
            return entries.firstOrNull {
                it.name.equals(normalized, ignoreCase = true) ||
                    it.shortLabel.equals(normalized, ignoreCase = true) ||
                    it.displayLabel.equals(normalized, ignoreCase = true)
            } ?: if (normalized.contains("offline", ignoreCase = true) ||
                normalized.contains("local", ignoreCase = true) ||
                normalized.contains("device", ignoreCase = true)
            ) {
                OFFLINE
            } else {
                ONLINE
            }
        }
    }
}

/**
 * User-configurable Default Chat on Wake routing policy.
 */
enum class DefaultWakeChatRoutingMode(val displayLabel: String, val description: String) {
    LAST_ACTIVE_CHAT(
        displayLabel = "Last Active Chat",
        description = "Routes wake-word detections to the most recently opened chat session"
    ),
    PINNED_FAVORITE_CHAT(
        displayLabel = "Pinned / Favorite Chat",
        description = "Routes wake-word detections to your designated pinned or favorite chat"
    ),
    CREATE_NEW_CHAT(
        displayLabel = "Create New Chat",
        description = "Automatically creates and opens a new chat session on wake-word detection"
    );

    companion object {
        fun fromName(raw: String?): DefaultWakeChatRoutingMode {
            if (raw.isNullOrBlank()) return LAST_ACTIVE_CHAT
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: LAST_ACTIVE_CHAT
        }
    }
}

/**
 * 4-tier per-chat priority level (`Critical`, `High`, `Normal`, `Low`) weighted with
 * contextual signals (location, time of day, and recent activity) when a general wake word is used.
 */
enum class ChatPriorityLevel(
    val weight: Int,
    val displayLabel: String,
    val shortBadge: String
) {
    CRITICAL(weight = 40, displayLabel = "Critical Priority", shortBadge = "Critical"),
    HIGH(weight = 25, displayLabel = "High Priority", shortBadge = "High"),
    NORMAL(weight = 10, displayLabel = "Normal Priority", shortBadge = "Normal"),
    LOW(weight = 0, displayLabel = "Low Priority", shortBadge = "Low");

    fun nextCycledTier(): ChatPriorityLevel = when (this) {
        CRITICAL -> HIGH
        HIGH -> NORMAL
        NORMAL -> LOW
        LOW -> CRITICAL
    }

    companion object {
        fun fromName(raw: String?): ChatPriorityLevel {
            if (raw.isNullOrBlank()) return NORMAL
            return entries.firstOrNull {
                it.name.equals(raw.trim(), ignoreCase = true) ||
                    it.shortBadge.equals(raw.trim(), ignoreCase = true)
            } ?: NORMAL
        }
    }
}

/**
 * Location/place context profile used alongside coarse location (`ACCESS_COARSE_LOCATION`),
 * time of day, and recent activity to rank relevant chats.
 */
enum class ContextLocationProfile(
    val displayLabel: String,
    val preferredCategory: String
) {
    AUTO_DETECT("Auto (Coarse Location + Schedule)", "Work"),
    WORK("Work / Office", "Work"),
    HOME("Home / Family", "Personal"),
    LEARNING("Campus / Study Hub", "Learning"),
    ON_THE_GO("On the Go / Commute", "Personal");

    companion object {
        fun fromName(raw: String?): ContextLocationProfile {
            if (raw.isNullOrBlank()) return AUTO_DETECT
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: AUTO_DETECT
        }
    }
}

/**
 * User-configurable context trigger condition that maps a time-of-day, location profile,
 * or recent usage signal to a specific target chat.
 */
enum class ContextTriggerType(
    val displayLabel: String,
    val shortBadge: String
) {
    WORK_HOURS("Business Hours (Mon–Fri, 9 AM – 5 PM)", "Business Hours"),
    EVENING_RELAX("Evening & Family (6 PM – 11 PM)", "Evening"),
    MORNING_ROUTINE("Morning Routine (5 AM – 11 AM)", "Morning"),
    WEEKEND("Weekend Schedule (Sat–Sun)", "Weekend"),
    LOCATION_WORK("Location: Work / Office", "At Work"),
    LOCATION_HOME("Location: Home / Family", "At Home"),
    LOCATION_LEARNING("Location: Campus / Study Hub", "Campus"),
    RECENTLY_ACTIVE("Recent App Usage (Last Active Chat)", "Recent Usage");

    companion object {
        fun fromName(raw: String?): ContextTriggerType? {
            if (raw.isNullOrBlank()) return null
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
        }
    }
}

data class ContextChatTriggerRule(
    val contextType: ContextTriggerType,
    val targetChatId: Long,
    val autoOpenDirectly: Boolean = false,
    val isEnabled: Boolean = true
)

/**
 * Configurable action executed when a wake word is detected.
 */
enum class WakeWordActionType(
    val displayLabel: String,
    val shortBadge: String
) {
    OPEN_CHAT("Open Linked Chat", "Open Chat"),
    START_NEW_CHAT("Start New Chat / Story", "New Chat"),
    SUMMARIZE_RECENT("Open Chat & Summarize History", "Summarize"),
    START_PROFILE_PROMPT("Open Chat & Run Initial Profile Prompt", "Profile Prompt"),
    TOGGLE_QUIET_MODE("Toggle Quiet Mode", "Quiet Mode"),
    OPEN_SEARCH("Open Cross-Chat Search", "Search Chats");

    companion object {
        fun fromName(raw: String?): WakeWordActionType {
            if (raw.isNullOrBlank()) return OPEN_CHAT
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: OPEN_CHAT
        }
    }
}

data class WakeWordActionMetadata(
    val actionType: WakeWordActionType = WakeWordActionType.OPEN_CHAT,
    val newChatTitle: String? = null,
    val starterPrompt: String? = null
)

data class ResolvedLocationContext(
    val effectiveProfile: ContextLocationProfile,
    val hasCoarseLocationPermission: Boolean,
    val coarseLocationSummary: String?,
    val displaySummary: String
)

/**
 * Snapshot of the dynamic battery life calculation displayed in the Low Power Mode settings menu.
 */
data class BatteryDrainEstimate(
    val batteryPercent: Int,
    val remainingChargeMah: Float,
    val currentDrainMa: Float,
    val activeWakeDrainMa: Float,
    val lowPowerDrainMa: Float,
    val estimatedHoursRemaining: Float,
    val bonusHoursSaved: Float,
    val lowPowerModeEnabled: Boolean,
    val formattedLabel: String
)

/**
 * User-selectable chat message typography & density tier for the full-width scrolling feed
 * on the Samsung Galaxy Note 20 5G (`SM-N981U`, `412dp × 915dp`).
 *
 * Defaults to [COMPACT] (`13.sp` body / `18.sp` line height).
 */
enum class ChatTextSizeMode(
    val displayLabel: String,
    val shortLabel: String,
    val bodyFontSizeSp: Int,
    val bodyLineHeightSp: Int,
    val codeFontSizeSp: Int,
    val codeLineHeightSp: Int,
    val headerFontSizeSp: Int
) {
    COMPACT(
        displayLabel = "Compact (13sp)",
        shortLabel = "13sp",
        bodyFontSizeSp = 13,
        bodyLineHeightSp = 18,
        codeFontSizeSp = 12,
        codeLineHeightSp = 16,
        headerFontSizeSp = 11
    ),
    STANDARD(
        displayLabel = "Standard (15sp)",
        shortLabel = "15sp",
        bodyFontSizeSp = 15,
        bodyLineHeightSp = 21,
        codeFontSizeSp = 13,
        codeLineHeightSp = 18,
        headerFontSizeSp = 12
    );

    companion object {
        fun fromNameOrLabel(raw: String?): ChatTextSizeMode {
            if (raw.isNullOrBlank()) return COMPACT
            val clean = raw.trim()
            return entries.firstOrNull {
                it.name.equals(clean, ignoreCase = true) ||
                    it.displayLabel.equals(clean, ignoreCase = true) ||
                    it.shortLabel.equals(clean, ignoreCase = true)
            } ?: if (clean.contains("15") || clean.contains("standard", ignoreCase = true)) {
                STANDARD
            } else {
                COMPACT
            }
        }
    }
}

/**
 * User-configurable Notification Delivery Mode persisted in [AppSettingsManager]:
 * - [AUDIBLE]: Standard sound + vibration alert delivery
 * - [VIBRATION]: Haptic vibration only (sound muted)
 * - [SILENT]: Silent visual delivery (zero sound, zero vibration)
 */
enum class NotificationDeliveryMode(
    val displayLabel: String,
    val description: String
) {
    AUDIBLE(
        displayLabel = "Audible",
        description = "Full audible chime and haptic alert delivery"
    ),
    VIBRATION(
        displayLabel = "Vibration",
        description = "Tactile vibration alerts with notification sound muted"
    ),
    SILENT(
        displayLabel = "Silent",
        description = "Silent visual-only notifications with sound and vibration muted"
    );

    companion object {
        fun fromName(raw: String?): NotificationDeliveryMode {
            if (raw.isNullOrBlank()) return AUDIBLE
            return entries.firstOrNull {
                it.name.equals(raw.trim(), ignoreCase = true) ||
                    it.displayLabel.equals(raw.trim(), ignoreCase = true)
            } ?: AUDIBLE
        }
    }
}

data class CriticalDazzleAlertState(
    val alertId: Long,
    val title: String,
    val subtitle: String,
    val categoryLabel: String,
    val deliveryMode: NotificationDeliveryMode,
    val triggeredAtMs: Long = System.currentTimeMillis()
)

/**
 * Far-field acoustic environment preset persisted in Jetpack DataStore via [AppSettingsManager].
 * Defaults to [RELAXED_FAR_FIELD] to lower the minimum RMS/VAD gate for articulated-arm tablet
 * and desk-stand wake-word pickup.
 */
enum class WakeWordEnvironmentPreset(
    val displayLabel: String,
    val minVadRmsDb: Float,
    val minPcmSampleAbs: Int,
    val description: String
) {
    RELAXED_FAR_FIELD(
        displayLabel = "Relaxed / Far-Field",
        minVadRmsDb = 10.0f,
        minPcmSampleAbs = 85,
        description = "Lowered VAD/RMS floor (10 dB) for articulated-arm tablet & far-field pickup"
    ),
    BALANCED(
        displayLabel = "Balanced",
        minVadRmsDb = 18.0f,
        minPcmSampleAbs = 180,
        description = "Balanced VAD/RMS floor (18 dB) for handheld & arm's-length speech"
    ),
    STRICT(
        displayLabel = "Strict",
        minVadRmsDb = 26.0f,
        minPcmSampleAbs = 320,
        description = "Elevated VAD/RMS floor (26 dB) to reject background chatter & TV audio"
    );

    companion object {
        fun fromName(raw: String?): WakeWordEnvironmentPreset {
            if (raw.isNullOrBlank()) return RELAXED_FAR_FIELD
            val clean = raw.trim()
            return entries.firstOrNull {
                it.name.equals(clean, ignoreCase = true) ||
                    it.displayLabel.equals(clean, ignoreCase = true)
            } ?: RELAXED_FAR_FIELD
        }
    }
}

/**
 * User-configurable intensity preset for the Cyber-AMOLED Chat Response Dazzler Pulse Ring.
 * Defaults to [SUBTLE] for non-distracting specular feedback around the chat message window.
 */
enum class DazzlerWaveIntensity(
    val displayLabel: String,
    val alphaMultiplier: Float,
    val haloWidthDp: Float,
    val coreStrokeDp: Float,
    val description: String
) {
    SUBTLE(
        displayLabel = "Subtle",
        alphaMultiplier = 0.72f,
        haloWidthDp = 6.0f,
        coreStrokeDp = 1.45f,
        description = "Delicate Cyber-AMOLED specular perimeter shimmer (Default)"
    ),
    BALANCED(
        displayLabel = "Balanced",
        alphaMultiplier = 1.0f,
        haloWidthDp = 9.0f,
        coreStrokeDp = 1.80f,
        description = "Crisp cyan-violet sweep with luminous white-gold wave crest"
    ),
    VIVID(
        displayLabel = "Vivid",
        alphaMultiplier = 1.28f,
        haloWidthDp = 12.0f,
        coreStrokeDp = 2.15f,
        description = "Pronounced Cyber-AMOLED wave crest & inward specular halo"
    );

    companion object {
        fun fromName(raw: String?): DazzlerWaveIntensity {
            if (raw.isNullOrBlank()) return SUBTLE
            val clean = raw.trim()
            return entries.firstOrNull {
                it.name.equals(clean, ignoreCase = true) ||
                    it.displayLabel.equals(clean, ignoreCase = true)
            } ?: SUBTLE
        }
    }
}

enum class AdaptiveSamplingMode(
    val displayLabel: String,
    val description: String,
    val backgroundStride: Int,
    val backgroundPollingMs: Long
) {
    BALANCED_ADAPTIVE(
        displayLabel = "Balanced Adaptive",
        description = "Foreground 1/1 @ 60ms • Background throttles to 1/3 PCM frames @ 220ms",
        backgroundStride = 3,
        backgroundPollingMs = 220L
    ),
    ULTRA_BATTERY_SAVER(
        displayLabel = "Ultra Battery Saver",
        description = "Background & screen-off throttle to 1/5 PCM frames @ 450ms for max standby",
        backgroundStride = 5,
        backgroundPollingMs = 450L
    ),
    LOW_LATENCY_READY(
        displayLabel = "Low-Latency Ready",
        description = "Keep 1/1 PCM analysis on active screens; light 1/2 stride in background",
        backgroundStride = 2,
        backgroundPollingMs = 110L
    );

    companion object {
        fun fromName(raw: String?): AdaptiveSamplingMode {
            if (raw.isNullOrBlank()) return BALANCED_ADAPTIVE
            val clean = raw.trim()
            return entries.firstOrNull {
                it.name.equals(clean, ignoreCase = true) ||
                    it.displayLabel.equals(clean, ignoreCase = true)
            } ?: BALANCED_ADAPTIVE
        }
    }
}

enum class ListeningWaveformTheme(
    val displayLabel: String,
    val description: String
) {
    HARMONIC_BARS("Harmonic Bars", "Classic Gemi multi-band equalizer bars with glowing caps"),
    NEON_PULSE_WAVE("Neon Pulse Wave", "Dual phase-shifted neon sine pulse oscillations"),
    SIGNAL_LINE("Signal Line", "Crisp single-line voice-activation trace with soft horizon glow"),
    AURORA_RIBBON("Aurora Ribbon", "Fluid layered aurora ribbon waves synced to voice RMS"),
    SPECTRUM_DOTS("Spectrum Dots", "Particle frequency matrix dancing across octaves"),
    TACTICAL_SONAR("Tactical Sonar", "Concentric radar telemetry rings & signal core"),
    MODERN_PULSE("Modern Pulse", "Clean expanding modern harmonic rings synced to voice energy"),
    CLASSIC_WAVE("Classic Wave", "Timeless smooth symmetrical analog waveform oscillator"),
    MINIMALIST_GLOW("Minimalist Glow", "Subtle serene breathing orb halo for low-distraction listening");

    companion object {
        fun fromName(raw: String?): ListeningWaveformTheme {
            if (raw.isNullOrBlank()) return HARMONIC_BARS
            val clean = raw.trim()
            entries.firstOrNull {
                it.name.equals(clean, ignoreCase = true) ||
                    it.displayLabel.equals(clean, ignoreCase = true)
            }?.let { return it }
            return when {
                clean.equals("pulse", ignoreCase = true) -> NEON_PULSE_WAVE
                clean.equals("line", ignoreCase = true) -> SIGNAL_LINE
                clean.equals("aurora", ignoreCase = true) -> AURORA_RIBBON
                clean.equals("bars", ignoreCase = true) -> HARMONIC_BARS
                clean.equals("dots", ignoreCase = true) -> SPECTRUM_DOTS
                clean.equals("sonar", ignoreCase = true) -> TACTICAL_SONAR
                clean.equals("modern", ignoreCase = true) -> MODERN_PULSE
                clean.equals("classic", ignoreCase = true) -> CLASSIC_WAVE
                clean.equals("minimalist", ignoreCase = true) || clean.equals("glow", ignoreCase = true) -> MINIMALIST_GLOW
                else -> HARMONIC_BARS
            }
        }
    }
}





