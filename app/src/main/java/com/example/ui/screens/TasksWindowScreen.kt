package com.example.ui.screens

import android.content.Context
import android.os.Build
import android.os.Vibrator
import android.os.VibrationEffect
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.tasks.GoogleTaskItem
import com.example.tasks.GoogleTaskList
import com.example.tasks.GoogleTasksRepository
import com.example.tasks.VoiceTaskParser
import com.example.ui.auth.GoogleAuthManager
import com.example.ui.components.showAudioGatedSnackbar
import com.example.util.TasksDataStoreManager
import com.example.voice.WakeWordVoiceService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksWindowScreen(
    onNavigateBack: () -> Unit = {}
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val repository = remember { GoogleTasksRepository(context) }

    val taskLists by repository.taskListsState.collectAsStateWithLifecycle()
    val tasks by repository.tasksState.collectAsStateWithLifecycle()
    val isSyncing by repository.isSyncingState.collectAsStateWithLifecycle()
    val errorMessage by repository.errorMessageState.collectAsStateWithLifecycle()
    val requiresPermissionGrant by repository.requiresPermissionGrantState.collectAsStateWithLifecycle()
    val dataStoreConfig by TasksDataStoreManager.observeConfig(context).collectAsStateWithLifecycle(initialValue = com.example.util.TasksDataStoreConfig())

    var selectedListId by remember(dataStoreConfig.selectedTaskListId, taskLists) {
        mutableStateOf(
            dataStoreConfig.selectedTaskListId ?: taskLists.firstOrNull()?.id
        )
    }

    var showNewTaskDialog by remember { mutableStateOf(false) }
    var showNewListDialog by remember { mutableStateOf(false) }
    var newTaskTitleInput by remember { mutableStateOf("") }
    var newListNameInput by remember { mutableStateOf("") }

    val snackbarHostState = remember { SnackbarHostState() }

    BackHandler(onBack = onNavigateBack)

    val tasksConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { _ ->
        coroutineScope.launch {
            runCatching { GoogleAuthManager.requestTasksAuthorization(context) }
            repository.syncTasksIfNeeded(forceBypassCooldown = true, isForegroundResume = false)
        }
    }

    val requestAndLaunchTasksConsent: () -> Unit = {
        coroutineScope.launch {
            val authResult = runCatching { GoogleAuthManager.requestTasksAuthorization(context) }.getOrNull()
            if (authResult?.hasResolution() == true && authResult.pendingIntent != null) {
                com.example.util.SafeMultiWindowLauncher.launchIntentSenderSafely(
                    launcher = tasksConsentLauncher,
                    pendingIntent = authResult.pendingIntent
                ) {
                    coroutineScope.launch {
                        snackbarHostState.showAudioGatedSnackbar(
                            context = context,
                            message = "Unable to open Google Tasks authorization window.",
                            category = "TASKS_AUTH"
                        )
                    }
                }
            } else {
                repository.syncTasksIfNeeded(forceBypassCooldown = true, isForegroundResume = false)
            }
        }
    }

    // Auto-sync on entry if enabled and cooldown elapsed
    LaunchedEffect(Unit) {
        repository.syncTasksIfNeeded(forceBypassCooldown = false, isForegroundResume = false)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            // Accessible Voice-to-Task FAB with wake listener pause handshake
            FloatingActionButton(
                onClick = {
                    coroutineScope.launch {
                        // Pause background wake listener to prevent ERROR_RECOGNIZER_BUSY
                        try {
                            WakeWordVoiceService.pauseForUiDictation(context)
                        } catch (e: Exception) {
                            // Ignored if not running
                        }
                        delay(100L)
                        showNewTaskDialog = true
                    }
                },
                modifier = Modifier
                    .padding(24.dp)
                    .size(56.dp)
                    .testTag("voice_to_task_fab"),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) {
                Icon(Icons.Default.Mic, contentDescription = "Add task by voice")
            }
        }
    ) { paddingValues ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .background(MaterialTheme.colorScheme.background)
                .testTag("tasks_window_screen")
        ) {
            if (maxWidth < 48.dp || maxHeight < 48.dp) {
                return@BoxWithConstraints
            }
            val isTablet = maxWidth >= 600.dp

            if (isTablet) {
                // Tablet Canonical Two-Pane Split-Screen
                Row(modifier = Modifier.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    // Left Pane: Task Lists & Sync Controls / Hands-Free Toggle
                    Surface(
                        modifier = Modifier.weight(0.35f).fillMaxHeight(),
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                IconButton(
                                    onClick = onNavigateBack,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("tasks_window_back_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "Back"
                                    )
                                }
                                Text(
                                    text = "Google Task Lists",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Button(
                                onClick = {
                                    coroutineScope.launch {
                                        repository.syncTasksIfNeeded(forceBypassCooldown = true, isForegroundResume = false)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("manual_sync_button")
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(if (isSyncing) "Syncing..." else "Sync Now")
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = { showNewListDialog = true },
                                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("add_list_button")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("New List")
                            }
                            Spacer(modifier = Modifier.height(16.dp))

                            // Hands-Free Task Voice Toggle (Default OFF)
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(text = "Hands-Free Task Voice", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                                        Text(text = "Allow voice commands like 'Read my tasks'", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Switch(
                                        checked = dataStoreConfig.handsFreeTaskVoiceEnabled,
                                        onCheckedChange = { enabled ->
                                            coroutineScope.launch {
                                                TasksDataStoreManager.setHandsFreeTaskVoiceEnabled(context, enabled)
                                            }
                                        },
                                        modifier = Modifier.testTag("hands_free_task_voice_switch")
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))
                            Divider()
                            Spacer(modifier = Modifier.height(16.dp))
                            LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(taskLists, key = { list -> list.id }) { list ->
                                    val isSelected = list.id == selectedListId
                                    Surface(
                                        modifier = Modifier.fillMaxWidth().clickable {
                                            selectedListId = list.id
                                            coroutineScope.launch {
                                                TasksDataStoreManager.setSelectedTaskListId(context, list.id)
                                            }
                                        }.testTag("task_list_item_${list.id}"),
                                        shape = MaterialTheme.shapes.medium,
                                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
                                    ) {
                                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.List, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Text(text = list.title, style = MaterialTheme.typography.bodyLarge, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Right Pane: Active Tasks & Details
                    Surface(
                        modifier = Modifier.weight(0.65f).fillMaxHeight(),
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        TasksDetailPane(
                            selectedListId = selectedListId,
                            taskLists = taskLists,
                            tasks = tasks,
                            errorMessage = errorMessage,
                            requiresPermissionGrant = requiresPermissionGrant,
                            isSyncing = isSyncing,
                            onToggleTask = { taskId ->
                                coroutineScope.launch {
                                    val updated = repository.toggleTaskCompletion(taskId)
                                    triggerHaptics(context)
                                    if (updated != null) {
                                        val result = snackbarHostState.showAudioGatedSnackbar(
                                            context = context,
                                            message = "Task \"${updated.title}\" updated.",
                                            actionLabel = "Undo",
                                            duration = SnackbarDuration.Short,
                                            category = "TASKS_UPDATE"
                                        )
                                        if (result == SnackbarResult.ActionPerformed) {
                                            repository.toggleTaskCompletion(taskId) // Undo toggle
                                        }
                                    }
                                }
                            },
                            onDeleteTask = { taskId ->
                                coroutineScope.launch {
                                    val deleted = repository.deleteTask(taskId)
                                    triggerHaptics(context)
                                    if (deleted != null) {
                                        val result = snackbarHostState.showAudioGatedSnackbar(
                                            context = context,
                                            message = "Task deleted.",
                                            actionLabel = "Undo",
                                            duration = SnackbarDuration.Short,
                                            category = "TASKS_DELETE"
                                        )
                                        if (result == SnackbarResult.ActionPerformed) {
                                            repository.restoreTask(deleted) // Undo delete
                                        }
                                    }
                                }
                            },
                            onGrantPermission = requestAndLaunchTasksConsent,
                            onOpenNewTaskDialog = { showNewTaskDialog = true }
                        )
                    }
                }
            } else {
                // Handheld Single-Pane Layout (< 600.dp)
                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    // Top Action Bar & List Selector
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            IconButton(
                                onClick = onNavigateBack,
                                modifier = Modifier
                                    .size(48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("tasks_window_back_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back"
                                )
                            }
                            Text(
                                text = "Google Tasks",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = {
                                    coroutineScope.launch { repository.syncTasksIfNeeded(forceBypassCooldown = true, isForegroundResume = false) }
                                },
                                modifier = Modifier.size(48.dp).testTag("handheld_sync_button")
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = "Manual Refresh")
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // List Selector Dropdown / Bar
                    var expandedDropdown by remember { mutableStateOf(false) }
                    val currentListName = taskLists.find { it.id == selectedListId }?.title ?: "Select Task List"
                    Box(modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { expandedDropdown = true },
                            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("list_selector_button")
                        ) {
                            Icon(Icons.Default.List, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = currentListName)
                        }
                        DropdownMenu(expanded = expandedDropdown, onDismissRequest = { expandedDropdown = false }) {
                            taskLists.forEach { list ->
                                DropdownMenuItem(
                                    text = { Text(list.title) },
                                    onClick = {
                                        selectedListId = list.id
                                        expandedDropdown = false
                                        coroutineScope.launch {
                                            TasksDataStoreManager.setSelectedTaskListId(context, list.id)
                                        }
                                    }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Hands-Free Task Voice Toggle Bar (Default OFF)
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp).fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = "Hands-Free Task Voice", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                                Text(text = "Enable voice task control", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(
                                checked = dataStoreConfig.handsFreeTaskVoiceEnabled,
                                onCheckedChange = { enabled ->
                                    coroutineScope.launch {
                                        TasksDataStoreManager.setHandsFreeTaskVoiceEnabled(context, enabled)
                                    }
                                },
                                modifier = Modifier.testTag("hands_free_task_voice_switch_handheld")
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Detail Content Pane
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        TasksDetailPane(
                            selectedListId = selectedListId,
                            taskLists = taskLists,
                            tasks = tasks,
                            errorMessage = errorMessage,
                            requiresPermissionGrant = requiresPermissionGrant,
                            isSyncing = isSyncing,
                            onToggleTask = { taskId ->
                                coroutineScope.launch {
                                    val updated = repository.toggleTaskCompletion(taskId)
                                    triggerHaptics(context)
                                    if (updated != null) {
                                        val result = snackbarHostState.showAudioGatedSnackbar(
                                            context = context,
                                            message = "Task updated.",
                                            actionLabel = "Undo",
                                            duration = SnackbarDuration.Short,
                                            category = "TASKS_UPDATE"
                                        )
                                        if (result == SnackbarResult.ActionPerformed) {
                                            repository.toggleTaskCompletion(taskId)
                                        }
                                    }
                                }
                            },
                            onDeleteTask = { taskId ->
                                coroutineScope.launch {
                                    val deleted = repository.deleteTask(taskId)
                                    triggerHaptics(context)
                                    if (deleted != null) {
                                        val result = snackbarHostState.showAudioGatedSnackbar(
                                            context = context,
                                            message = "Task deleted.",
                                            actionLabel = "Undo",
                                            duration = SnackbarDuration.Short,
                                            category = "TASKS_DELETE"
                                        )
                                        if (result == SnackbarResult.ActionPerformed) {
                                            repository.restoreTask(deleted)
                                        }
                                    }
                                }
                            },
                            onGrantPermission = requestAndLaunchTasksConsent,
                            onOpenNewTaskDialog = { showNewTaskDialog = true }
                        )
                    }
                }
            }
        }
    }

    // New Task Dialog with resume wake listener handshake after 300ms settle buffer
    if (showNewTaskDialog) {
        AlertDialog(
            onDismissRequest = {
                showNewTaskDialog = false
                coroutineScope.launch {
                    delay(300L) // POST_TTS_SETTLE_BUFFER_MS
                    try {
                        WakeWordVoiceService.resumeAfterUiDictation(context)
                    } catch (e: Exception) {
                        // Ignored
                    }
                }
            },
            title = { Text("Create New Task") },
            text = {
                Column {
                    OutlinedTextField(
                        value = newTaskTitleInput,
                        onValueChange = { newTaskTitleInput = it },
                        label = { Text("Task title or voice input") },
                        modifier = Modifier.fillMaxWidth().testTag("new_task_title_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newTaskTitleInput.isNotBlank()) {
                            val parsed = VoiceTaskParser.parseSpokenInput(newTaskTitleInput)
                            val targetList = selectedListId ?: taskLists.firstOrNull()?.id ?: "default_list_1"
                            coroutineScope.launch {
                                repository.createNewTask(
                                    listId = targetList,
                                    title = parsed.title,
                                    notes = "Created via Gemi Assistant",
                                    due = parsed.due,
                                    priority = parsed.priority
                                )
                                triggerHaptics(context)
                            }
                            newTaskTitleInput = ""
                            showNewTaskDialog = false
                            coroutineScope.launch {
                                delay(300L)
                                try {
                                    WakeWordVoiceService.resumeAfterUiDictation(context)
                                } catch (e: Exception) {}
                            }
                        }
                    },
                    modifier = Modifier.testTag("confirm_create_task_button")
                ) {
                    Text("Add Task")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showNewTaskDialog = false
                    coroutineScope.launch {
                        delay(300L)
                        try {
                            WakeWordVoiceService.resumeAfterUiDictation(context)
                        } catch (e: Exception) {}
                    }
                }) {
                    Text("Cancel")
                }
            }
        )
    }

    // New Task List Dialog
    if (showNewListDialog) {
        AlertDialog(
            onDismissRequest = { showNewListDialog = false },
            title = { Text("Create Task List") },
            text = {
                OutlinedTextField(
                    value = newListNameInput,
                    onValueChange = { newListNameInput = it },
                    label = { Text("List Name") },
                    modifier = Modifier.fillMaxWidth().testTag("new_list_name_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newListNameInput.isNotBlank()) {
                            coroutineScope.launch {
                                repository.createNewTaskList(newListNameInput)
                            }
                            newListNameInput = ""
                            showNewListDialog = false
                        }
                    },
                    modifier = Modifier.testTag("confirm_create_list_button")
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewListDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun TasksDetailPane(
    selectedListId: String?,
    taskLists: List<GoogleTaskList>,
    tasks: List<GoogleTaskItem>,
    errorMessage: String?,
    requiresPermissionGrant: Boolean,
    isSyncing: Boolean,
    onToggleTask: (String) -> Unit,
    onDeleteTask: (String) -> Unit,
    onGrantPermission: () -> Unit,
    onOpenNewTaskDialog: () -> Unit
) {
    val filteredTasks = tasks.filter { selectedListId == null || it.listId == selectedListId }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        // Non-blocking Error / Retry Banner with OAuth 403 / Grant Permission action
        if (errorMessage != null) {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.medium
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    if (requiresPermissionGrant) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = onGrantPermission,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.height(48.dp).testTag("grant_tasks_permission_button")
                        ) {
                            Icon(Icons.Default.Security, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Grant Tasks Permission")
                        }
                    }
                }
            }
        }

        if (isSyncing) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Tasks in List",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Button(
                onClick = onOpenNewTaskDialog,
                modifier = Modifier.height(48.dp).testTag("add_task_button")
            ) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(modifier = Modifier.width(4.dp))
                Text("Add Task")
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (filteredTasks.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "No tasks found in this list.\nTap Add Task or use voice assistant to create one.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filteredTasks, key = { task -> "${task.listId}:${task.id}" }) { task ->
                    Surface(
                        modifier = Modifier.fillMaxWidth().testTag("task_item_${task.id}"),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = task.status == "completed",
                                onCheckedChange = { onToggleTask(task.id) },
                                modifier = Modifier.testTag("checkbox_${task.id}")
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = task.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (task.status == "completed") MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (!task.notes.isNullOrBlank()) {
                                    Text(
                                        text = task.notes!!,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (!task.due.isNullOrBlank()) {
                                    Text(
                                        text = "Due (UTC): ${task.due} [${task.priority}]",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onDeleteTask(task.id) },
                                modifier = Modifier.size(48.dp).testTag("delete_task_${task.id}")
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete task", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun triggerHaptics(context: Context) {
    try {
        val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator?.vibrate(VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            vibrator?.vibrate(50)
        }
    } catch (e: Exception) {}
}
