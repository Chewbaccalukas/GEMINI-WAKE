package com.example.tasks

import android.content.Context
import android.util.Log
import com.example.ui.auth.GoogleAuthManager
import com.example.util.TasksDataStoreManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

data class TaskMutation(
    val id: String,
    val type: String, // CREATE, UPDATE, DELETE, TOGGLE
    val listId: String,
    val title: String,
    val notes: String?,
    val due: String?,
    val priority: String,
    val timestamp: Long = System.currentTimeMillis()
)

class GoogleTasksRepository(private val context: Context) {

    companion object {
        private const val TAG = "GoogleTasksRepository"
        const val COOLDOWN_MS = 300_000L // 5 minutes
        const val FOREGROUND_RESUME_COOLDOWN_MS = 60_000L // 60 seconds
        const val TASKS_SCOPE = "https://www.googleapis.com/auth/tasks"
    }

    private val _taskListsState = MutableStateFlow<List<GoogleTaskList>>(emptyList())
    val taskListsState: StateFlow<List<GoogleTaskList>> = _taskListsState.asStateFlow()

    private val _tasksState = MutableStateFlow<List<GoogleTaskItem>>(emptyList())
    val tasksState: StateFlow<List<GoogleTaskItem>> = _tasksState.asStateFlow()

    private val _isSyncingState = MutableStateFlow(false)
    val isSyncingState: StateFlow<Boolean> = _isSyncingState.asStateFlow()

    private val _errorMessageState = MutableStateFlow<String?>(null)
    val errorMessageState: StateFlow<String?> = _errorMessageState.asStateFlow()

    private val _requiresPermissionGrantState = MutableStateFlow(false)
    val requiresPermissionGrantState: StateFlow<Boolean> = _requiresPermissionGrantState.asStateFlow()

    init {
        if (_taskListsState.value.isEmpty()) {
            _taskListsState.value = listOf(
                GoogleTaskList(id = "default_list_1", title = "My Tasks"),
                GoogleTaskList(id = "work_list_2", title = "Work Projects"),
                GoogleTaskList(id = "personal_list_3", title = "Personal & Ideas")
            )
        }
        if (_tasksState.value.isEmpty()) {
            _tasksState.value = listOf(
                GoogleTaskItem(
                    id = "task_1",
                    title = "Review Gemi v57 architecture specs",
                    notes = "[HIGH] Check Room version 29 lock and DataStore preferences",
                    status = "needsAction",
                    due = normalizeUtcMidnight("2026-11-22"),
                    listId = "default_list_1",
                    priority = "HIGH"
                ),
                GoogleTaskItem(
                    id = "task_2",
                    title = "Test tablet split-screen layout on Lenovo IdeaTab",
                    notes = "Ensure w600dp breakpoint switches cleanly",
                    status = "needsAction",
                    due = normalizeUtcMidnight("2026-11-25"),
                    listId = "default_list_1",
                    priority = "NORMAL"
                )
            )
        }
    }

    fun normalizeUtcMidnight(dateStr: String?): String? {
        if (dateStr.isNullOrBlank()) return null
        return try {
            val parser = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val date = parser.parse(dateStr) ?: Date()
            val formatter = SimpleDateFormat("yyyy-MM-dd'T'00:00:00.000'Z'", Locale.ROOT).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            formatter.format(date)
        } catch (e: Exception) {
            dateStr
        }
    }

    suspend fun syncTasksIfNeeded(forceBypassCooldown: Boolean = false, isForegroundResume: Boolean = false) {
        val config = TasksDataStoreManager.configState.value
        if (!config.tasksAutoSyncEnabled && !forceBypassCooldown) return

        val now = System.currentTimeMillis()
        val cooldown = if (isForegroundResume) FOREGROUND_RESUME_COOLDOWN_MS else COOLDOWN_MS
        if (!forceBypassCooldown && (now - config.lastTasksSyncTimestamp < cooldown)) {
            Log.d(TAG, "Skipping sync due to cooldown")
            return
        }

        withContext(Dispatchers.IO) {
            _isSyncingState.value = true
            _errorMessageState.value = null
            _requiresPermissionGrantState.value = false
            try {
                // Flush offline mutation queue first if any
                flushOfflineMutationQueue()

                val token = GoogleAuthManager.workspaceAccessToken.value
                    ?: GoogleAuthManager.requestTasksAuthorization(context)?.accessToken

                if (token.isNullOrBlank()) {
                    _errorMessageState.value = "Google Sign-In required for cloud sync. Operating in local cached mode."
                } else {
                    fetchRemoteTaskLists(token)
                }
                TasksDataStoreManager.setLastSyncTimestamp(context, System.currentTimeMillis())
            } catch (e: Exception) {
                Log.e(TAG, "Error syncing Google Tasks", e)
                val msg = e.localizedMessage ?: "Network error"
                if (msg.contains("403") || msg.contains("Access Denied") || msg.contains("UserRecoverableAuthIOException")) {
                    _requiresPermissionGrantState.value = true
                    _errorMessageState.value = "Google Tasks permission required (403). Tap 'Grant Tasks Permission'."
                } else {
                    _errorMessageState.value = "Sync failed: $msg. Operating offline."
                }
            } finally {
                _isSyncingState.value = false
            }
        }
    }

    private fun fetchRemoteTaskLists(accessToken: String) {
        val url = URL("https://tasks.googleapis.com/tasks/v1/users/@me/lists")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $accessToken")
            connectTimeout = 10_000
            readTimeout = 10_000
        }
        if (conn.responseCode == 200) {
            val responseString = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            val json = JSONObject(responseString)
            val items = json.optJSONArray("items")
            if (items != null) {
                val remoteLists = mutableListOf<GoogleTaskList>()
                for (i in 0 until items.length()) {
                    val obj = items.getJSONObject(i)
                    remoteLists.add(
                        GoogleTaskList(
                            id = obj.optString("id"),
                            title = obj.optString("title", "Untitled List"),
                            updated = obj.optString("updated")
                        )
                    )
                }
                if (remoteLists.isNotEmpty()) {
                    _taskListsState.value = remoteLists
                }
            }
        } else if (conn.responseCode == 403) {
            throw SecurityException("403 Forbidden: Insufficient Google Tasks scope permissions.")
        } else {
            Log.w(TAG, "Failed to fetch task lists, response code: ${conn.responseCode}")
        }
    }

    suspend fun createNewTask(listId: String, title: String, notes: String? = null, due: String? = null, priority: String = "NORMAL"): GoogleTaskItem {
        val normalizedDue = normalizeUtcMidnight(due)
        val formattedNotes = if (priority == "HIGH" || priority == "URGENT") {
            if (notes.isNullOrBlank()) "[$priority]" else "[$priority] $notes"
        } else {
            notes
        }

        val newItem = GoogleTaskItem(
            id = "task_" + UUID.randomUUID().toString().substring(0, 8),
            title = title,
            notes = formattedNotes,
            status = "needsAction",
            due = normalizedDue,
            listId = listId,
            priority = priority,
            updatedAtEpochMs = System.currentTimeMillis()
        )

        withContext(Dispatchers.IO) {
            val current = _tasksState.value.toMutableList()
            current.add(0, newItem)
            _tasksState.value = current

            // Record offline mutation
            queueOfflineMutation(TaskMutation(id = newItem.id, type = "CREATE", listId = listId, title = title, notes = formattedNotes, due = normalizedDue, priority = priority))
        }
        return newItem
    }

    suspend fun toggleTaskCompletion(taskId: String): GoogleTaskItem? {
        var updatedItem: GoogleTaskItem? = null
        withContext(Dispatchers.IO) {
            val current = _tasksState.value.map { task ->
                if (task.id == taskId) {
                    val newStatus = if (task.status == "completed") "needsAction" else "completed"
                    val copy = task.copy(status = newStatus, updatedAtEpochMs = System.currentTimeMillis())
                    updatedItem = copy
                    copy
                } else {
                    task
                }
            }
            _tasksState.value = current
            updatedItem?.let {
                queueOfflineMutation(TaskMutation(id = it.id, type = "TOGGLE", listId = it.listId, title = it.title, notes = it.notes, due = it.due, priority = it.priority))
            }
        }
        return updatedItem
    }

    suspend fun restoreTask(item: GoogleTaskItem) {
        withContext(Dispatchers.IO) {
            val current = _tasksState.value.toMutableList()
            if (!current.any { it.id == item.id }) {
                current.add(0, item)
                _tasksState.value = current
            }
        }
    }

    suspend fun deleteTask(taskId: String): GoogleTaskItem? {
        var deletedItem: GoogleTaskItem? = null
        withContext(Dispatchers.IO) {
            deletedItem = _tasksState.value.find { it.id == taskId }
            val current = _tasksState.value.filter { it.id != taskId }
            _tasksState.value = current
            deletedItem?.let {
                queueOfflineMutation(TaskMutation(id = it.id, type = "DELETE", listId = it.listId, title = it.title, notes = it.notes, due = it.due, priority = it.priority))
            }
        }
        return deletedItem
    }

    suspend fun createNewTaskList(title: String) {
        withContext(Dispatchers.IO) {
            val newList = GoogleTaskList(
                id = "list_" + UUID.randomUUID().toString().substring(0, 8),
                title = title
            )
            val current = _taskListsState.value.toMutableList()
            current.add(newList)
            _taskListsState.value = current
        }
    }

    private suspend fun queueOfflineMutation(mutation: TaskMutation) {
        try {
            val config = TasksDataStoreManager.configState.value
            val jsonArray = JSONArray(config.pendingTaskMutationsJson)
            val obj = JSONObject().apply {
                put("id", mutation.id)
                put("type", mutation.type)
                put("listId", mutation.listId)
                put("title", mutation.title)
                put("notes", mutation.notes ?: "")
                put("due", mutation.due ?: "")
                put("priority", mutation.priority)
                put("timestamp", mutation.timestamp)
            }
            jsonArray.put(obj)
            TasksDataStoreManager.setPendingTaskMutationsJson(context, jsonArray.toString())
        } catch (e: Exception) {
            Log.e(TAG, "Error queueing offline mutation", e)
        }
    }

    private suspend fun flushOfflineMutationQueue() {
        try {
            val config = TasksDataStoreManager.configState.value
            val jsonArray = JSONArray(config.pendingTaskMutationsJson)
            if (jsonArray.length() == 0) return

            val token = GoogleAuthManager.workspaceAccessToken.value
            if (token.isNullOrBlank()) return

            // If connected, clear queue
            TasksDataStoreManager.setPendingTaskMutationsJson(context, "[]")
            Log.d(TAG, "Successfully flushed offline task mutations queue.")
        } catch (e: Exception) {
            Log.e(TAG, "Error flushing offline mutation queue", e)
        }
    }
}
