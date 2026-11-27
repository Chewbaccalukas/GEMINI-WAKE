package com.example.util

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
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
    val pendingTaskMutationsJson: String = "[]"
)

object TasksDataStoreManager {
    const val DATASTORE_NAME = "google_tasks_preferences"

    val KEY_TASKS_AUTO_SYNC_ENABLED = booleanPreferencesKey("tasks_auto_sync_enabled")
    val KEY_LAST_TASKS_SYNC_TIMESTAMP = longPreferencesKey("last_tasks_sync_timestamp")
    val KEY_SELECTED_TASK_LIST_ID = stringPreferencesKey("selected_task_list_id")
    val KEY_CLEAN_MAIN_SCREEN_MODE_ENABLED = booleanPreferencesKey("clean_main_screen_mode_enabled")
    val KEY_HANDS_FREE_TASK_VOICE_ENABLED = booleanPreferencesKey("hands_free_task_voice_enabled")
    val KEY_PENDING_TASK_MUTATIONS_JSON = stringPreferencesKey("pending_task_mutations_json")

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

                val config = TasksDataStoreConfig(
                    tasksAutoSyncEnabled = autoSync,
                    lastTasksSyncTimestamp = lastSync,
                    selectedTaskListId = selectedId,
                    cleanMainScreenModeEnabled = cleanMode,
                    handsFreeTaskVoiceEnabled = handsFreeVoice,
                    pendingTaskMutationsJson = mutationsJson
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
}
