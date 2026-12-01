package com.example.util

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

val Context.tasksPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = TasksDataStoreManager.DATASTORE_NAME
)

data class TasksDataStoreConfig(
    val tasksAutoSyncEnabled: Boolean = true,
    val lastTasksSyncTimestamp: Long = 0L,
    val selectedTaskListId: String? = null,
    val cleanMainScreenModeEnabled: Boolean = false,
    val handsFreeTaskVoiceEnabled: Boolean = false,
    val pendingTaskMutationsJson: String = "[]",
    val autoConvertPrioritizedMessagesEnabled: Boolean = true,
    val geminiTaskRefinementEnabled: Boolean = true,
    val convertedTaskMessageIds: Set<Long> = emptySet(),
    val suppressedTaskMessageIds: Set<Long> = emptySet(),
    val totalAutoConvertedCount: Int = 0
)

object TasksDataStoreManager {
    const val DATASTORE_NAME = "google_tasks_preferences"
    private const val MAX_TRACKED_MESSAGE_IDS = 500

    val KEY_TASKS_AUTO_SYNC_ENABLED = booleanPreferencesKey("tasks_auto_sync_enabled")
    val KEY_LAST_TASKS_SYNC_TIMESTAMP = longPreferencesKey("last_tasks_sync_timestamp")
    val KEY_SELECTED_TASK_LIST_ID = stringPreferencesKey("selected_task_list_id")
    val KEY_CLEAN_MAIN_SCREEN_MODE_ENABLED = booleanPreferencesKey("clean_main_screen_mode_enabled")
    val KEY_HANDS_FREE_TASK_VOICE_ENABLED = booleanPreferencesKey("hands_free_task_voice_enabled")
    val KEY_PENDING_TASK_MUTATIONS_JSON = stringPreferencesKey("pending_task_mutations_json")
    val KEY_AUTO_CONVERT_PRIORITIZED_ENABLED = booleanPreferencesKey("auto_convert_prioritized_messages_enabled")
    val KEY_GEMINI_TASK_REFINEMENT_ENABLED = booleanPreferencesKey("gemini_task_refinement_enabled")
    val KEY_CONVERTED_TASK_MESSAGE_IDS = stringPreferencesKey("converted_task_message_ids")
    val KEY_SUPPRESSED_TASK_MESSAGE_IDS = stringPreferencesKey("suppressed_task_message_ids")
    val KEY_TOTAL_AUTO_CONVERTED_COUNT = intPreferencesKey("total_auto_converted_count")

    private val _configState = MutableStateFlow(TasksDataStoreConfig())
    val configState: StateFlow<TasksDataStoreConfig> = _configState.asStateFlow()

    private val dataStoreLock = Any()
    @Volatile
    private var sharedDataStore: DataStore<Preferences>? = null

    private fun resolveDataStore(context: Context): DataStore<Preferences> {
        sharedDataStore?.let { return it }
        return synchronized(dataStoreLock) {
            sharedDataStore ?: (context.applicationContext ?: context).tasksPreferencesDataStore.also {
                sharedDataStore = it
            }
        }
    }

    internal fun parseBoundedIdCsv(raw: String?): Set<Long> {
        if (raw.isNullOrBlank()) return emptySet()
        return raw.split(',')
            .mapNotNull { it.trim().toLongOrNull() }
            .filter { it > 0L }
            .takeLast(MAX_TRACKED_MESSAGE_IDS)
            .toCollection(LinkedHashSet())
    }

    internal fun serializeBoundedIdCsv(ids: Set<Long>): String {
        if (ids.isEmpty()) return ""
        val bounded = if (ids.size > MAX_TRACKED_MESSAGE_IDS) {
            ids.toList().takeLast(MAX_TRACKED_MESSAGE_IDS)
        } else {
            ids.toList()
        }
        return bounded.joinToString(",")
    }

    fun observeConfig(context: Context): Flow<TasksDataStoreConfig> {
        val store = resolveDataStore(context)
        return store.data
            .catch { exception ->
                if (exception is IOException) {
                    emit(emptyPreferences())
                } else {
                    throw exception
                }
            }
            .map { preferences ->
                val autoSync = preferences[KEY_TASKS_AUTO_SYNC_ENABLED] ?: true
                val lastSync = preferences[KEY_LAST_TASKS_SYNC_TIMESTAMP] ?: 0L
                val selectedId = preferences[KEY_SELECTED_TASK_LIST_ID]
                val cleanMode = preferences[KEY_CLEAN_MAIN_SCREEN_MODE_ENABLED] ?: false
                val handsFreeVoice = preferences[KEY_HANDS_FREE_TASK_VOICE_ENABLED] ?: false
                val mutationsJson = preferences[KEY_PENDING_TASK_MUTATIONS_JSON] ?: "[]"
                val autoConvert = preferences[KEY_AUTO_CONVERT_PRIORITIZED_ENABLED] ?: true
                val geminiRefine = preferences[KEY_GEMINI_TASK_REFINEMENT_ENABLED] ?: true
                val convertedIds = parseBoundedIdCsv(preferences[KEY_CONVERTED_TASK_MESSAGE_IDS])
                val suppressedIds = parseBoundedIdCsv(preferences[KEY_SUPPRESSED_TASK_MESSAGE_IDS])
                val totalConverted = preferences[KEY_TOTAL_AUTO_CONVERTED_COUNT] ?: convertedIds.size

                val config = TasksDataStoreConfig(
                    tasksAutoSyncEnabled = autoSync,
                    lastTasksSyncTimestamp = lastSync,
                    selectedTaskListId = selectedId,
                    cleanMainScreenModeEnabled = cleanMode,
                    handsFreeTaskVoiceEnabled = handsFreeVoice,
                    pendingTaskMutationsJson = mutationsJson,
                    autoConvertPrioritizedMessagesEnabled = autoConvert,
                    geminiTaskRefinementEnabled = geminiRefine,
                    convertedTaskMessageIds = convertedIds,
                    suppressedTaskMessageIds = suppressedIds,
                    totalAutoConvertedCount = totalConverted
                )
                _configState.value = config
                config
            }
    }

    suspend fun setAutoSyncEnabled(context: Context, enabled: Boolean) {
        resolveDataStore(context).edit { preferences ->
            preferences[KEY_TASKS_AUTO_SYNC_ENABLED] = enabled
        }
        _configState.value = _configState.value.copy(tasksAutoSyncEnabled = enabled)
    }

    suspend fun setLastSyncTimestamp(context: Context, timestamp: Long) {
        resolveDataStore(context).edit { preferences ->
            preferences[KEY_LAST_TASKS_SYNC_TIMESTAMP] = timestamp
        }
        _configState.value = _configState.value.copy(lastTasksSyncTimestamp = timestamp)
    }

    suspend fun setSelectedTaskListId(context: Context, listId: String?) {
        resolveDataStore(context).edit { preferences ->
            if (listId != null) {
                preferences[KEY_SELECTED_TASK_LIST_ID] = listId
            } else {
                preferences.remove(KEY_SELECTED_TASK_LIST_ID)
            }
        }
        _configState.value = _configState.value.copy(selectedTaskListId = listId)
    }

    suspend fun setCleanMainScreenModeEnabled(context: Context, enabled: Boolean) {
        resolveDataStore(context).edit { preferences ->
            preferences[KEY_CLEAN_MAIN_SCREEN_MODE_ENABLED] = enabled
        }
        _configState.value = _configState.value.copy(cleanMainScreenModeEnabled = enabled)
    }

    suspend fun setHandsFreeTaskVoiceEnabled(context: Context, enabled: Boolean) {
        resolveDataStore(context).edit { preferences ->
            preferences[KEY_HANDS_FREE_TASK_VOICE_ENABLED] = enabled
        }
        _configState.value = _configState.value.copy(handsFreeTaskVoiceEnabled = enabled)
    }

    suspend fun setPendingTaskMutationsJson(context: Context, json: String) {
        resolveDataStore(context).edit { preferences ->
            preferences[KEY_PENDING_TASK_MUTATIONS_JSON] = json
        }
        _configState.value = _configState.value.copy(pendingTaskMutationsJson = json)
    }

    suspend fun setAutoConvertPrioritizedMessagesEnabled(context: Context, enabled: Boolean) {
        resolveDataStore(context).edit { preferences ->
            preferences[KEY_AUTO_CONVERT_PRIORITIZED_ENABLED] = enabled
        }
        _configState.value = _configState.value.copy(autoConvertPrioritizedMessagesEnabled = enabled)
    }

    suspend fun setGeminiTaskRefinementEnabled(context: Context, enabled: Boolean) {
        resolveDataStore(context).edit { preferences ->
            preferences[KEY_GEMINI_TASK_REFINEMENT_ENABLED] = enabled
        }
        _configState.value = _configState.value.copy(geminiTaskRefinementEnabled = enabled)
    }

    suspend fun recordConvertedMessageId(context: Context, messageId: Long) {
        if (messageId <= 0L) return
        var updatedSet: Set<Long> = emptySet()
        var updatedCount = 0
        resolveDataStore(context).edit { preferences ->
            val current = parseBoundedIdCsv(preferences[KEY_CONVERTED_TASK_MESSAGE_IDS]).toMutableList()
            val alreadyTracked = current.contains(messageId)
            if (alreadyTracked) {
                current.remove(messageId)
            }
            current.add(messageId)
            while (current.size > MAX_TRACKED_MESSAGE_IDS) {
                current.removeAt(0)
            }
            updatedSet = current.toCollection(LinkedHashSet())
            val prevCount = preferences[KEY_TOTAL_AUTO_CONVERTED_COUNT] ?: updatedSet.size
            updatedCount = if (alreadyTracked) prevCount else (prevCount + 1)
            preferences[KEY_CONVERTED_TASK_MESSAGE_IDS] = serializeBoundedIdCsv(updatedSet)
            preferences[KEY_TOTAL_AUTO_CONVERTED_COUNT] = updatedCount
        }
        _configState.value = _configState.value.copy(
            convertedTaskMessageIds = updatedSet,
            totalAutoConvertedCount = updatedCount
        )
    }

    suspend fun suppressMessageId(context: Context, messageId: Long) {
        if (messageId <= 0L) return
        var updatedSet: Set<Long> = emptySet()
        resolveDataStore(context).edit { preferences ->
            val current = parseBoundedIdCsv(preferences[KEY_SUPPRESSED_TASK_MESSAGE_IDS]).toMutableList()
            current.remove(messageId)
            current.add(messageId)
            while (current.size > MAX_TRACKED_MESSAGE_IDS) {
                current.removeAt(0)
            }
            updatedSet = current.toCollection(LinkedHashSet())
            preferences[KEY_SUPPRESSED_TASK_MESSAGE_IDS] = serializeBoundedIdCsv(updatedSet)
        }
        _configState.value = _configState.value.copy(suppressedTaskMessageIds = updatedSet)
    }

    suspend fun unsuppressMessageId(context: Context, messageId: Long) {
        if (messageId <= 0L) return
        var updatedSet: Set<Long> = emptySet()
        resolveDataStore(context).edit { preferences ->
            val current = parseBoundedIdCsv(preferences[KEY_SUPPRESSED_TASK_MESSAGE_IDS]).toMutableSet()
            current.remove(messageId)
            updatedSet = current.toCollection(LinkedHashSet())
            preferences[KEY_SUPPRESSED_TASK_MESSAGE_IDS] = serializeBoundedIdCsv(updatedSet)
        }
        _configState.value = _configState.value.copy(suppressedTaskMessageIds = updatedSet)
    }

    suspend fun clearListenerTrackingForTest(context: Context) {
        resolveDataStore(context).edit { preferences ->
            preferences.remove(KEY_CONVERTED_TASK_MESSAGE_IDS)
            preferences.remove(KEY_SUPPRESSED_TASK_MESSAGE_IDS)
            preferences[KEY_TOTAL_AUTO_CONVERTED_COUNT] = 0
            preferences[KEY_AUTO_CONVERT_PRIORITIZED_ENABLED] = true
            preferences[KEY_GEMINI_TASK_REFINEMENT_ENABLED] = true
            preferences[KEY_PENDING_TASK_MUTATIONS_JSON] = "[]"
        }
        _configState.value = _configState.value.copy(
            autoConvertPrioritizedMessagesEnabled = true,
            geminiTaskRefinementEnabled = true,
            convertedTaskMessageIds = emptySet(),
            suppressedTaskMessageIds = emptySet(),
            totalAutoConvertedCount = 0,
            pendingTaskMutationsJson = "[]"
        )
    }
}
