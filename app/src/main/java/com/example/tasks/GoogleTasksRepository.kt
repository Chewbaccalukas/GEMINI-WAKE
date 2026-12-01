package com.example.tasks

import android.content.Context
import android.util.Log
import com.example.ui.auth.GoogleAuthManager
import com.example.util.NetworkStatusTracker
import com.example.util.TasksDataStoreManager
import com.example.util.rethrowIfCancellation
import com.example.voice.BatterySaverMonitorWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

data class TaskMutation(
    val id: String,
    val type: String, // CREATE, UPDATE, DELETE, TOGGLE
    val listId: String,
    val title: String,
    val notes: String?,
    val due: String?,
    val priority: String,
    val status: String = "needsAction",
    val sourceMessageId: Long? = null,
    val sourceChatId: Long? = null,
    val conversionReason: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)

data class TasksHttpResponse(
    val code: Int,
    val body: String
)

fun interface TasksHttpTransport {
    fun execute(
        method: String,
        url: String,
        accessToken: String,
        jsonBody: String?
    ): TasksHttpResponse
}

class GoogleTasksRepository(private val context: Context) {

    private val appContext: Context = context.applicationContext ?: context
    private val mutationMutex = Mutex()

    companion object {
        private const val TAG = "GoogleTasksRepository"
        private const val BASE_URL = "https://tasks.googleapis.com/tasks/v1"
        const val COOLDOWN_MS = 300_000L // 5 minutes
        const val FOREGROUND_RESUME_COOLDOWN_MS = 60_000L // 60 seconds
        const val TASKS_SCOPE = "https://www.googleapis.com/auth/tasks"

        @Volatile
        private var sharedInstance: GoogleTasksRepository? = null
        private val instanceLock = Any()

        @Volatile
        private var httpTransportOverrideForTest: TasksHttpTransport? = null

        @Volatile
        private var networkConnectedOverrideForTest: Boolean? = null

        @Volatile
        private var lowBatteryBlockedOverrideForTest: Boolean? = null

        @Volatile
        private var accessTokenOverrideForTest: String? = null

        private val defaultHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build()
        }

        private val defaultHttpTransport = TasksHttpTransport { method, url, accessToken, jsonBody ->
            val mediaType = "application/json; charset=utf-8".toMediaType()
            val body = when (method.uppercase(Locale.ROOT)) {
                "POST", "PATCH", "PUT" -> (jsonBody ?: "{}").toRequestBody(mediaType)
                else -> null
            }
            val request = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $accessToken")
                .addHeader("Accept", "application/json")
                .method(method.uppercase(Locale.ROOT), body)
                .build()
            defaultHttpClient.newCall(request).execute().use { resp ->
                TasksHttpResponse(
                    code = resp.code,
                    body = resp.body?.string().orEmpty()
                )
            }
        }

        fun getInstance(context: Context): GoogleTasksRepository {
            sharedInstance?.let { return it }
            return synchronized(instanceLock) {
                sharedInstance ?: GoogleTasksRepository(context.applicationContext ?: context).also {
                    sharedInstance = it
                }
            }
        }

        fun configureForTest(
            httpTransport: TasksHttpTransport? = null,
            isOnline: Boolean? = null,
            isLowBatteryBlocked: Boolean? = null,
            accessToken: String? = null
        ) {
            httpTransportOverrideForTest = httpTransport
            networkConnectedOverrideForTest = isOnline
            lowBatteryBlockedOverrideForTest = isLowBatteryBlocked
            accessTokenOverrideForTest = accessToken
        }

        fun resetForTest() {
            httpTransportOverrideForTest = null
            networkConnectedOverrideForTest = null
            lowBatteryBlockedOverrideForTest = null
            accessTokenOverrideForTest = null
            sharedInstance = null
        }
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

    private val _pendingMutationCountState = MutableStateFlow(0)
    val pendingMutationCountState: StateFlow<Int> = _pendingMutationCountState.asStateFlow()

    private val _lastSyncOutcomeState = MutableStateFlow("Local ready")
    val lastSyncOutcomeState: StateFlow<String> = _lastSyncOutcomeState.asStateFlow()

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
        refreshPendingQueueCountFromConfig()
    }

    private fun refreshPendingQueueCountFromConfig() {
        val count = runCatching {
            JSONArray(TasksDataStoreManager.configState.value.pendingTaskMutationsJson).length()
        }.getOrDefault(0)
        _pendingMutationCountState.value = count
    }

    private fun isNetworkConnected(): Boolean {
        return networkConnectedOverrideForTest ?: runCatching {
            NetworkStatusTracker.resolveCurrentState(appContext).isConnected
        }.getOrDefault(false)
    }

    private fun isLowPowerBlocked(bypassBatteryGuard: Boolean): Boolean {
        if (bypassBatteryGuard) return false
        return lowBatteryBlockedOverrideForTest ?: runCatching {
            BatterySaverMonitorWorker.isLowBatterySyncBlocked(appContext)
        }.getOrDefault(false)
    }

    private suspend fun resolveAccessToken(allowSilentPrompt: Boolean): String? {
        accessTokenOverrideForTest?.takeIf { it.isNotBlank() }?.let { return it }
        GoogleAuthManager.workspaceAccessToken.value?.takeIf { it.isNotBlank() }?.let { return it }
        if (!allowSilentPrompt) return null
        return runCatching {
            GoogleAuthManager.requestTasksAuthorization(appContext)?.let { auth ->
                if (!auth.hasResolution()) auth.accessToken else null
            }
        }.getOrNull()
    }

    private fun activeTransport(): TasksHttpTransport = httpTransportOverrideForTest ?: defaultHttpTransport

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
        } catch (_: Exception) {
            dateStr
        }
    }

    suspend fun syncTasksIfNeeded(
        forceBypassCooldown: Boolean = false,
        isForegroundResume: Boolean = false,
        bypassBatteryGuard: Boolean = forceBypassCooldown
    ) {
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
                if (isLowPowerBlocked(bypassBatteryGuard)) {
                    refreshPendingQueueCountFromConfig()
                    _lastSyncOutcomeState.value = "Paused in Low Power (<15%) — ${_pendingMutationCountState.value} queued"
                    return@withContext
                }

                if (!isNetworkConnected()) {
                    refreshPendingQueueCountFromConfig()
                    _lastSyncOutcomeState.value = "Offline — ${_pendingMutationCountState.value} queued"
                    return@withContext
                }

                // Flush offline mutation queue first if any
                val flushedOk = flushOfflineMutationQueueInternal(
                    bypassBatteryGuard = bypassBatteryGuard,
                    allowSilentAuthPrompt = true
                )

                val token = resolveAccessToken(allowSilentPrompt = true)
                if (token.isNullOrBlank()) {
                    _errorMessageState.value = "Google Sign-In required for cloud sync. Operating in local cached mode."
                    _lastSyncOutcomeState.value = "Sign-in required (${_pendingMutationCountState.value} queued)"
                } else if (flushedOk) {
                    val lists = fetchRemoteTaskLists(token)
                    val targetListId = TasksDataStoreManager.configState.value.selectedTaskListId
                        ?.takeIf { id -> lists.any { it.id == id } }
                        ?: lists.firstOrNull()?.id
                        ?: _taskListsState.value.firstOrNull()?.id
                    if (!targetListId.isNullOrBlank()) {
                        fetchRemoteTasksForList(token, targetListId)
                    }
                    TasksDataStoreManager.setLastSyncTimestamp(appContext, System.currentTimeMillis())
                    _lastSyncOutcomeState.value = "Workspace Synced"
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "Tasks scope authorization required", e)
                _requiresPermissionGrantState.value = true
                _errorMessageState.value = "Google Tasks permission required (403). Tap 'Grant Tasks Permission'."
                _lastSyncOutcomeState.value = "Permission required (403)"
            } catch (e: Exception) {
                rethrowIfCancellation(e)
                Log.e(TAG, "Error syncing Google Tasks", e)
                val msg = e.localizedMessage ?: "Network error"
                if (msg.contains("403") || msg.contains("Access Denied") || msg.contains("UserRecoverableAuthIOException")) {
                    _requiresPermissionGrantState.value = true
                    _errorMessageState.value = "Google Tasks permission required (403). Tap 'Grant Tasks Permission'."
                    _lastSyncOutcomeState.value = "Permission required (403)"
                } else {
                    _errorMessageState.value = "Sync failed: $msg. Operating offline."
                    _lastSyncOutcomeState.value = "Offline fallback (${_pendingMutationCountState.value} queued)"
                }
            } finally {
                _isSyncingState.value = false
            }
        }
    }

    suspend fun flushOfflineMutationQueue(bypassBatteryGuard: Boolean = false): Int {
        return withContext(Dispatchers.IO) {
            flushOfflineMutationQueueInternal(
                bypassBatteryGuard = bypassBatteryGuard,
                allowSilentAuthPrompt = false
            )
            _pendingMutationCountState.value
        }
    }

    private fun executeWithTokenRefresh(
        method: String,
        url: String,
        initialToken: String,
        jsonBody: String?
    ): TasksHttpResponse {
        val transport = activeTransport()
        val first = transport.execute(method, url, initialToken, jsonBody)
        if (first.code == 401 && accessTokenOverrideForTest == null) {
            // Token expired; caller handles refresh in suspend context if needed
            return first
        }
        return first
    }

    private fun fetchRemoteTaskLists(accessToken: String): List<GoogleTaskList> {
        val resp = executeWithTokenRefresh(
            method = "GET",
            url = "$BASE_URL/users/@me/lists",
            initialToken = accessToken,
            jsonBody = null
        )
        if (resp.code == 200) {
            val json = JSONObject(resp.body)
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
                    return remoteLists
                }
            }
            return _taskListsState.value
        } else if (resp.code == 403 || resp.code == 401) {
            throw SecurityException("403 Forbidden: Insufficient Google Tasks scope permissions.")
        } else {
            Log.w(TAG, "Failed to fetch task lists, response code: ${resp.code}")
            return _taskListsState.value
        }
    }

    private fun fetchRemoteTasksForList(accessToken: String, listId: String) {
        val encodedListId = URLEncoder.encode(listId, "UTF-8")
        val url = "$BASE_URL/lists/$encodedListId/tasks?showCompleted=true&showHidden=false&maxResults=100"
        val resp = executeWithTokenRefresh(
            method = "GET",
            url = url,
            initialToken = accessToken,
            jsonBody = null
        )
        if (resp.code == 200) {
            val json = JSONObject(resp.body)
            val items = json.optJSONArray("items") ?: JSONArray()
            val remoteTasks = mutableListOf<GoogleTaskItem>()
            for (i in 0 until items.length()) {
                val obj = items.getJSONObject(i)
                val id = obj.optString("id")
                val title = obj.optString("title")
                if (id.isNotBlank() && title.isNotBlank()) {
                    val notes = obj.optString("notes").takeIf { it.isNotBlank() }
                    val priority = when {
                        notes?.contains("[URGENT]", ignoreCase = true) == true -> "URGENT"
                        notes?.contains("[HIGH]", ignoreCase = true) == true -> "HIGH"
                        else -> "NORMAL"
                    }
                    val existingLocal = _tasksState.value.find { it.id == id }
                    remoteTasks.add(
                        GoogleTaskItem(
                            id = id,
                            title = title,
                            notes = notes,
                            status = obj.optString("status", "needsAction"),
                            due = obj.optString("due").takeIf { it.isNotBlank() },
                            listId = listId,
                            priority = existingLocal?.priority ?: priority,
                            updatedAtEpochMs = System.currentTimeMillis(),
                            sourceMessageId = existingLocal?.sourceMessageId,
                            sourceChatId = existingLocal?.sourceChatId,
                            conversionReason = existingLocal?.conversionReason
                        )
                    )
                }
            }
            // Merge: keep tasks in other lists + local unsynced tasks in this list + remote tasks
            val otherListTasks = _tasksState.value.filter { it.listId != listId }
            val remoteIds = remoteTasks.mapTo(HashSet()) { it.id }
            val pendingLocalInThisList = _tasksState.value.filter {
                it.listId == listId && it.id.startsWith("task_") && it.id !in remoteIds
            }
            _tasksState.value = pendingLocalInThisList + remoteTasks + otherListTasks
        } else if (resp.code == 403 || resp.code == 401) {
            throw SecurityException("403 Forbidden: Insufficient Google Tasks scope permissions.")
        }
    }

    suspend fun createNewTask(
        listId: String,
        title: String,
        notes: String? = null,
        due: String? = null,
        priority: String = "NORMAL",
        sourceMessageId: Long? = null,
        sourceChatId: Long? = null,
        conversionReason: String? = null,
        pushImmediately: Boolean = true
    ): GoogleTaskItem {
        val normalizedDue = normalizeUtcMidnight(due)
        val formattedNotes = buildFormattedNotes(notes = notes, priority = priority, conversionReason = conversionReason)

        return withContext(Dispatchers.IO) {
            // Strict idempotency guard when originating from a chat message
            if (sourceMessageId != null) {
                val existing = _tasksState.value.firstOrNull { it.sourceMessageId == sourceMessageId }
                if (existing != null) {
                    return@withContext existing
                }
            }

            val newItem = GoogleTaskItem(
                id = "task_" + UUID.randomUUID().toString().substring(0, 8),
                title = title.trim().ifBlank { "New Task" },
                notes = formattedNotes,
                status = "needsAction",
                due = normalizedDue,
                listId = listId,
                priority = priority,
                updatedAtEpochMs = System.currentTimeMillis(),
                sourceMessageId = sourceMessageId,
                sourceChatId = sourceChatId,
                conversionReason = conversionReason
            )

            mutationMutex.withLock {
                if (sourceMessageId != null) {
                    val existing = _tasksState.value.firstOrNull { it.sourceMessageId == sourceMessageId }
                    if (existing != null) {
                        return@withLock existing
                    }
                }
                val current = _tasksState.value.toMutableList()
                current.add(0, newItem)
                _tasksState.value = current

                queueOfflineMutationLocked(
                    TaskMutation(
                        id = newItem.id,
                        type = "CREATE",
                        listId = listId,
                        title = newItem.title,
                        notes = formattedNotes,
                        due = normalizedDue,
                        priority = priority,
                        status = "needsAction",
                        sourceMessageId = sourceMessageId,
                        sourceChatId = sourceChatId,
                        conversionReason = conversionReason
                    )
                )
            }

            if (pushImmediately) {
                flushOfflineMutationQueueInternal(
                    bypassBatteryGuard = false,
                    allowSilentAuthPrompt = false
                )
            }

            // Return latest version (ID may have been remapped to remote Google Task ID)
            _tasksState.value.firstOrNull {
                (sourceMessageId != null && it.sourceMessageId == sourceMessageId) || it.id == newItem.id
            } ?: newItem
        }
    }

    private fun buildFormattedNotes(
        notes: String?,
        priority: String,
        conversionReason: String?
    ): String? {
        val base = notes?.trim().orEmpty()
        val prefix = when (priority.uppercase(Locale.ROOT)) {
            "URGENT" -> if (base.startsWith("[URGENT]", ignoreCase = true)) "" else "[URGENT]"
            "HIGH" -> if (base.startsWith("[HIGH]", ignoreCase = true)) "" else "[HIGH]"
            else -> ""
        }
        val reasonSuffix = conversionReason?.let { TaskConversionReason.fromRaw(it)?.displayLabel }
            ?.let { label -> if (base.contains(label, ignoreCase = true)) "" else " • Source: $label" }
            .orEmpty()
        val combined = buildString {
            if (prefix.isNotEmpty()) {
                append(prefix)
                if (base.isNotEmpty()) append(' ')
            }
            append(base)
            append(reasonSuffix)
        }.trim()
        return combined.ifBlank { null }
    }

    suspend fun toggleTaskCompletion(taskId: String): GoogleTaskItem? {
        var updatedItem: GoogleTaskItem? = null
        withContext(Dispatchers.IO) {
            mutationMutex.withLock {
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
                    queueOfflineMutationLocked(
                        TaskMutation(
                            id = it.id,
                            type = "TOGGLE",
                            listId = it.listId,
                            title = it.title,
                            notes = it.notes,
                            due = it.due,
                            priority = it.priority,
                            status = it.status,
                            sourceMessageId = it.sourceMessageId,
                            sourceChatId = it.sourceChatId,
                            conversionReason = it.conversionReason
                        )
                    )
                }
            }
            if (updatedItem != null) {
                flushOfflineMutationQueueInternal(
                    bypassBatteryGuard = false,
                    allowSilentAuthPrompt = false
                )
            }
        }
        return updatedItem
    }

    suspend fun restoreTask(item: GoogleTaskItem) {
        withContext(Dispatchers.IO) {
            item.sourceMessageId?.let { msgId ->
                TasksDataStoreManager.unsuppressMessageId(appContext, msgId)
            }
            mutationMutex.withLock {
                val current = _tasksState.value.toMutableList()
                if (!current.any { it.id == item.id }) {
                    current.add(0, item)
                    _tasksState.value = current
                }
                queueOfflineMutationLocked(
                    TaskMutation(
                        id = item.id,
                        type = "CREATE",
                        listId = item.listId,
                        title = item.title,
                        notes = item.notes,
                        due = item.due,
                        priority = item.priority,
                        status = item.status,
                        sourceMessageId = item.sourceMessageId,
                        sourceChatId = item.sourceChatId,
                        conversionReason = item.conversionReason
                    )
                )
            }
            flushOfflineMutationQueueInternal(
                bypassBatteryGuard = false,
                allowSilentAuthPrompt = false
            )
        }
    }

    suspend fun deleteTask(taskId: String): GoogleTaskItem? {
        var deletedItem: GoogleTaskItem? = null
        withContext(Dispatchers.IO) {
            mutationMutex.withLock {
                deletedItem = _tasksState.value.find { it.id == taskId }
                val current = _tasksState.value.filter { it.id != taskId }
                _tasksState.value = current
                deletedItem?.let { item ->
                    item.sourceMessageId?.let { msgId ->
                        TasksDataStoreManager.suppressMessageId(appContext, msgId)
                    }
                    queueOfflineMutationLocked(
                        TaskMutation(
                            id = item.id,
                            type = "DELETE",
                            listId = item.listId,
                            title = item.title,
                            notes = item.notes,
                            due = item.due,
                            priority = item.priority,
                            status = item.status,
                            sourceMessageId = item.sourceMessageId,
                            sourceChatId = item.sourceChatId,
                            conversionReason = item.conversionReason
                        )
                    )
                }
            }
            if (deletedItem != null) {
                flushOfflineMutationQueueInternal(
                    bypassBatteryGuard = false,
                    allowSilentAuthPrompt = false
                )
            }
        }
        return deletedItem
    }

    suspend fun createNewTaskList(title: String) {
        val cleanTitle = title.trim().ifBlank { "Untitled List" }
        withContext(Dispatchers.IO) {
            val localId = "list_" + UUID.randomUUID().toString().substring(0, 8)
            var resolvedList = GoogleTaskList(id = localId, title = cleanTitle)

            val token = resolveAccessToken(allowSilentPrompt = false)
            if (!token.isNullOrBlank() && isNetworkConnected() && !isLowPowerBlocked(false)) {
                runCatching {
                    val payload = JSONObject().put("title", cleanTitle).toString()
                    val resp = activeTransport().execute("POST", "$BASE_URL/users/@me/lists", token, payload)
                    if (resp.code in 200..299 && resp.body.isNotBlank()) {
                        val obj = JSONObject(resp.body)
                        val remoteId = obj.optString("id")
                        if (remoteId.isNotBlank()) {
                            resolvedList = GoogleTaskList(
                                id = remoteId,
                                title = obj.optString("title", cleanTitle),
                                updated = obj.optString("updated")
                            )
                        }
                    }
                }
            }

            val current = _taskListsState.value.toMutableList()
            current.add(resolvedList)
            _taskListsState.value = current
        }
    }

    private suspend fun queueOfflineMutationLocked(mutation: TaskMutation) {
        try {
            val config = TasksDataStoreManager.configState.value
            val jsonArray = runCatching { JSONArray(config.pendingTaskMutationsJson) }.getOrElse { JSONArray() }
            val obj = JSONObject().apply {
                put("id", mutation.id)
                put("type", mutation.type)
                put("listId", mutation.listId)
                put("title", mutation.title)
                put("notes", mutation.notes ?: "")
                put("due", mutation.due ?: "")
                put("priority", mutation.priority)
                put("status", mutation.status)
                mutation.sourceMessageId?.let { put("sourceMessageId", it) }
                mutation.sourceChatId?.let { put("sourceChatId", it) }
                mutation.conversionReason?.let { put("conversionReason", it) }
                put("timestamp", mutation.timestamp)
            }
            jsonArray.put(obj)
            TasksDataStoreManager.setPendingTaskMutationsJson(appContext, jsonArray.toString())
            _pendingMutationCountState.value = jsonArray.length()
            if (!isNetworkConnected()) {
                _lastSyncOutcomeState.value = "Queued offline (${jsonArray.length()} pending)"
            }
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Log.e(TAG, "Error queueing offline mutation", e)
        }
    }

    private suspend fun flushOfflineMutationQueueInternal(
        bypassBatteryGuard: Boolean,
        allowSilentAuthPrompt: Boolean
    ): Boolean {
        return mutationMutex.withLock {
            try {
                val config = TasksDataStoreManager.configState.value
                val jsonArray = runCatching { JSONArray(config.pendingTaskMutationsJson) }.getOrElse { JSONArray() }
                if (jsonArray.length() == 0) {
                    _pendingMutationCountState.value = 0
                    return@withLock true
                }

                if (isLowPowerBlocked(bypassBatteryGuard)) {
                    _pendingMutationCountState.value = jsonArray.length()
                    _lastSyncOutcomeState.value = "Queued in Low Power (${jsonArray.length()} pending)"
                    return@withLock false
                }

                if (!isNetworkConnected()) {
                    _pendingMutationCountState.value = jsonArray.length()
                    _lastSyncOutcomeState.value = "Queued offline (${jsonArray.length()} pending)"
                    return@withLock false
                }

                var token = resolveAccessToken(allowSilentPrompt = allowSilentAuthPrompt)
                if (token.isNullOrBlank()) {
                    _pendingMutationCountState.value = jsonArray.length()
                    _lastSyncOutcomeState.value = "Local only (${jsonArray.length()} pending sign-in)"
                    return@withLock false
                }

                val pending = mutableListOf<JSONObject>()
                for (i in 0 until jsonArray.length()) {
                    pending.add(jsonArray.getJSONObject(i))
                }

                val idRemap = mutableMapOf<String, String>()
                val remaining = mutableListOf<JSONObject>()
                var hitPermissionError = false
                var hitTransientFailure = false

                for (index in pending.indices) {
                    val obj = pending[index]
                    if (hitPermissionError || hitTransientFailure) {
                        remaining.add(remapMutationObjectId(obj, idRemap))
                        continue
                    }

                    val mappedObj = remapMutationObjectId(obj, idRemap)
                    val type = mappedObj.optString("type", "CREATE")
                    val taskId = mappedObj.optString("id")
                    val listId = mappedObj.optString("listId").ifBlank { "@default" }
                    val encodedListId = URLEncoder.encode(listId, "UTF-8")

                    val activeToken = token ?: break
                    val resp = executeMutationHttp(
                        type = type,
                        taskId = taskId,
                        encodedListId = encodedListId,
                        obj = mappedObj,
                        token = activeToken
                    ).let { firstResp ->
                        if (firstResp.code == 401 && accessTokenOverrideForTest == null) {
                            val refreshed = GoogleAuthManager.refreshTasksAccessTokenSilently(appContext)
                            if (!refreshed.isNullOrBlank()) {
                                token = refreshed
                                executeMutationHttp(
                                    type = type,
                                    taskId = taskId,
                                    encodedListId = encodedListId,
                                    obj = mappedObj,
                                    token = refreshed
                                )
                            } else {
                                firstResp
                            }
                        } else {
                            firstResp
                        }
                    }

                    when {
                        resp.code in 200..299 -> {
                            if (type == "CREATE" && resp.body.isNotBlank()) {
                                val remoteId = runCatching { JSONObject(resp.body).optString("id") }.getOrNull()
                                if (!remoteId.isNullOrBlank() && remoteId != taskId) {
                                    idRemap[taskId] = remoteId
                                    _tasksState.value = _tasksState.value.map { item ->
                                        if (item.id == taskId) item.copy(id = remoteId) else item
                                    }
                                }
                            }
                        }
                        type == "DELETE" && (resp.code == 404 || resp.code == 410) -> {
                            // Already deleted remotely
                        }
                        resp.code == 403 || resp.code == 401 -> {
                            hitPermissionError = true
                            _requiresPermissionGrantState.value = true
                            _errorMessageState.value = "Google Tasks permission required (${resp.code}). Tap 'Grant Tasks Permission'."
                            remaining.add(mappedObj)
                        }
                        else -> {
                            hitTransientFailure = true
                            Log.w(TAG, "Deferred mutation $type/$taskId due to HTTP ${resp.code}")
                            remaining.add(mappedObj)
                        }
                    }
                }

                val remainingArray = JSONArray().apply { remaining.forEach { put(it) } }
                TasksDataStoreManager.setPendingTaskMutationsJson(appContext, remainingArray.toString())
                _pendingMutationCountState.value = remaining.size
                if (!hitPermissionError && remaining.isEmpty()) {
                    _requiresPermissionGrantState.value = false
                    _errorMessageState.value = null
                }
                _lastSyncOutcomeState.value = when {
                    hitPermissionError -> "Permission required (${remaining.size} queued)"
                    remaining.isEmpty() -> "Workspace Synced"
                    else -> "Queued (${remaining.size} pending)"
                }
                !hitPermissionError && remaining.isEmpty()
            } catch (e: Exception) {
                rethrowIfCancellation(e)
                Log.e(TAG, "Error flushing offline mutation queue", e)
                _lastSyncOutcomeState.value = "Offline fallback (${_pendingMutationCountState.value} queued)"
                false
            }
        }
    }

    private fun remapMutationObjectId(obj: JSONObject, idRemap: Map<String, String>): JSONObject {
        val currentId = obj.optString("id")
        val mappedId = idRemap[currentId] ?: return obj
        return JSONObject(obj.toString()).put("id", mappedId)
    }

    private fun executeMutationHttp(
        type: String,
        taskId: String,
        encodedListId: String,
        obj: JSONObject,
        token: String
    ): TasksHttpResponse {
        val transport = activeTransport()
        val encodedTaskId = URLEncoder.encode(taskId, "UTF-8")
        return when (type.uppercase(Locale.ROOT)) {
            "CREATE" -> {
                val payload = JSONObject().apply {
                    put("title", obj.optString("title", "New Task"))
                    obj.optString("notes").takeIf { it.isNotBlank() }?.let { put("notes", it) }
                    obj.optString("due").takeIf { it.isNotBlank() }?.let { put("due", it) }
                    put("status", obj.optString("status", "needsAction"))
                }.toString()
                transport.execute("POST", "$BASE_URL/lists/$encodedListId/tasks", token, payload)
            }
            "TOGGLE", "UPDATE" -> {
                val payload = JSONObject().apply {
                    put("id", taskId)
                    put("title", obj.optString("title", "Task"))
                    put("status", obj.optString("status", "needsAction"))
                    obj.optString("notes").takeIf { it.isNotBlank() }?.let { put("notes", it) }
                    obj.optString("due").takeIf { it.isNotBlank() }?.let { put("due", it) }
                }.toString()
                transport.execute("PATCH", "$BASE_URL/lists/$encodedListId/tasks/$encodedTaskId", token, payload)
            }
            "DELETE" -> {
                if (taskId.startsWith("task_")) {
                    // Never pushed remotely; nothing to delete on server
                    TasksHttpResponse(code = 204, body = "")
                } else {
                    transport.execute("DELETE", "$BASE_URL/lists/$encodedListId/tasks/$encodedTaskId", token, null)
                }
            }
            else -> TasksHttpResponse(code = 200, body = "")
        }
    }
}
