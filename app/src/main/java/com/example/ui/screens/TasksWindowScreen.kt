package com.example.ui.screens

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.tasks.GoogleTaskItem
import com.example.tasks.GoogleTaskList
import com.example.tasks.GoogleTasksRepository
import com.example.tasks.PrioritizedMessageTaskListenerService
import com.example.tasks.PrioritizedTaskListenerTelemetry
import com.example.tasks.TaskConversionReason
import com.example.tasks.VoiceTaskParser
import com.example.ui.auth.GoogleAuthManager
import com.example.ui.components.showAudioGatedSnackbar
import com.example.util.TasksDataStoreConfig
import com.example.util.TasksDataStoreManager
import com.example.voice.WakeWordVoiceService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksWindowScreen(
    onNavigateBack: () -> Unit = {},
    repositoryOverride: GoogleTasksRepository? = null
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val repository = remember(repositoryOverride) {
        repositoryOverride ?: GoogleTasksRepository.getInstance(context)
    }

    val taskLists by repository.taskListsState.collectAsStateWithLifecycle()
    val tasks by repository.tasksState.collectAsStateWithLifecycle()
    val isSyncing by repository.isSyncingState.collectAsStateWithLifecycle()
    val errorMessage by repository.errorMessageState.collectAsStateWithLifecycle()
    val requiresPermissionGrant by repository.requiresPermissionGrantState.collectAsStateWithLifecycle()
    val pendingMutationCount by repository.pendingMutationCountState.collectAsStateWithLifecycle()
    val lastSyncOutcome by repository.lastSyncOutcomeState.collectAsStateWithLifecycle()
    val listenerTelemetry by PrioritizedMessageTaskListenerService.telemetryState.collectAsStateWithLifecycle()
    val dataStoreConfig by TasksDataStoreManager.observeConfig(context)
        .collectAsStateWithLifecycle(initialValue = TasksDataStoreConfig())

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
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    coroutineScope.launch {
                        try {
                            WakeWordVoiceService.pauseForUiDictation(context)
                        } catch (_: Exception) {
                        }
                        delay(100L)
                        showNewTaskDialog = true
                    }
                },
                modifier = Modifier
                    .padding(16.dp)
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
                // Tablet Canonical Two-Pane Split-Screen (Lenovo IdeaTab Gen 2 w800dp+)
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // Left Pane: Task Lists, Sync & Auto-Convert Listener Controls
                    Surface(
                        modifier = Modifier
                            .weight(0.35f)
                            .fillMaxHeight(),
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        tonalElevation = 2.dp
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(14.dp)
                        ) {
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
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        coroutineScope.launch {
                                            repository.syncTasksIfNeeded(
                                                forceBypassCooldown = true,
                                                isForegroundResume = false
                                            )
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("manual_sync_button")
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (isSyncing) "Syncing..." else "Sync Now",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                OutlinedButton(
                                    onClick = { showNewListDialog = true },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("add_list_button")
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("New List", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            AutoConvertListenerCard(
                                enabled = dataStoreConfig.autoConvertPrioritizedMessagesEnabled,
                                geminiRefineEnabled = dataStoreConfig.geminiTaskRefinementEnabled,
                                telemetry = listenerTelemetry,
                                convertedCount = dataStoreConfig.totalAutoConvertedCount,
                                pendingQueueCount = pendingMutationCount,
                                lastSyncOutcome = lastSyncOutcome,
                                switchTestTag = "auto_convert_prioritized_switch",
                                compact = true,
                                onToggleAutoConvert = { enabled ->
                                    coroutineScope.launch {
                                        TasksDataStoreManager.setAutoConvertPrioritizedMessagesEnabled(context, enabled)
                                    }
                                },
                                onToggleGeminiRefinement = { enabled ->
                                    coroutineScope.launch {
                                        TasksDataStoreManager.setGeminiTaskRefinementEnabled(context, enabled)
                                    }
                                },
                                onFlushQueue = {
                                    coroutineScope.launch {
                                        repository.flushOfflineMutationQueue(bypassBatteryGuard = true)
                                        repository.syncTasksIfNeeded(forceBypassCooldown = true, isForegroundResume = false)
                                    }
                                }
                            )

                            Spacer(modifier = Modifier.height(8.dp))

                            // Hands-Free Task Voice Toggle (Default OFF)
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                        .fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Hands-Free Task Voice",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = "Commands like 'Read my tasks'",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                            .toggleable(
                                                value = dataStoreConfig.handsFreeTaskVoiceEnabled,
                                                role = Role.Switch,
                                                onValueChange = { enabled ->
                                                    coroutineScope.launch {
                                                        TasksDataStoreManager.setHandsFreeTaskVoiceEnabled(context, enabled)
                                                    }
                                                }
                                            )
                                            .testTag("hands_free_task_voice_switch"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Switch(
                                            checked = dataStoreConfig.handsFreeTaskVoiceEnabled,
                                            onCheckedChange = null
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            HorizontalDivider()
                            Spacer(modifier = Modifier.height(10.dp))

                            LazyColumn(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(taskLists, key = { list -> list.id }) { list ->
                                    val isSelected = list.id == selectedListId
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .clickable {
                                                selectedListId = list.id
                                                coroutineScope.launch {
                                                    TasksDataStoreManager.setSelectedTaskListId(context, list.id)
                                                }
                                            }
                                            .testTag("task_list_item_${list.id}"),
                                        shape = MaterialTheme.shapes.medium,
                                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(Icons.Default.List, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Text(
                                                text = list.title,
                                                style = MaterialTheme.typography.bodyLarge,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Right Pane: Active Tasks & Details
                    Surface(
                        modifier = Modifier
                            .weight(0.65f)
                            .fillMaxHeight(),
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 1.dp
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
            } else {
                // Handheld Single-Pane Layout (< 600.dp, e.g. Samsung Galaxy Note 20 5G)
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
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
                                text = "Google Tasks",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        IconButton(
                            onClick = {
                                coroutineScope.launch {
                                    repository.syncTasksIfNeeded(
                                        forceBypassCooldown = true,
                                        isForegroundResume = false
                                    )
                                }
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("handheld_sync_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Manual Refresh")
                        }
                    }

                    // Handheld Detail & Scrollable Controls Pane (keeps top app bar pinned and ensures tasks never clip)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        TasksDetailPane(
                            selectedListId = selectedListId,
                            taskLists = taskLists,
                            tasks = tasks,
                            errorMessage = errorMessage,
                            requiresPermissionGrant = requiresPermissionGrant,
                            isSyncing = isSyncing,
                            headerContent = {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    // List Selector Dropdown / Bar
                                    var expandedDropdown by remember { mutableStateOf(false) }
                                    val currentListName = taskLists.find { it.id == selectedListId }?.title ?: "Select Task List"
                                    Box(modifier = Modifier.fillMaxWidth()) {
                                        OutlinedButton(
                                            onClick = { expandedDropdown = true },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(48.dp)
                                                .testTag("list_selector_button")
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

                                    // Auto-Convert Prioritized Chats Listener Card
                                    AutoConvertListenerCard(
                                        enabled = dataStoreConfig.autoConvertPrioritizedMessagesEnabled,
                                        geminiRefineEnabled = dataStoreConfig.geminiTaskRefinementEnabled,
                                        telemetry = listenerTelemetry,
                                        convertedCount = dataStoreConfig.totalAutoConvertedCount,
                                        pendingQueueCount = pendingMutationCount,
                                        lastSyncOutcome = lastSyncOutcome,
                                        switchTestTag = "auto_convert_prioritized_switch_handheld",
                                        compact = false,
                                        onToggleAutoConvert = { enabled ->
                                            coroutineScope.launch {
                                                TasksDataStoreManager.setAutoConvertPrioritizedMessagesEnabled(context, enabled)
                                            }
                                        },
                                        onToggleGeminiRefinement = { enabled ->
                                            coroutineScope.launch {
                                                TasksDataStoreManager.setGeminiTaskRefinementEnabled(context, enabled)
                                            }
                                        },
                                        onFlushQueue = {
                                            coroutineScope.launch {
                                                repository.flushOfflineMutationQueue(bypassBatteryGuard = true)
                                                repository.syncTasksIfNeeded(forceBypassCooldown = true, isForegroundResume = false)
                                            }
                                        }
                                    )

                                    // Hands-Free Task Voice Toggle Bar (Default OFF)
                                    Surface(
                                        shape = MaterialTheme.shapes.medium,
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                                .fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "Hands-Free Task Voice",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.Bold
                                                )
                                                Text(
                                                    text = "Enable voice task control",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                                    .toggleable(
                                                        value = dataStoreConfig.handsFreeTaskVoiceEnabled,
                                                        role = Role.Switch,
                                                        onValueChange = { enabled ->
                                                            coroutineScope.launch {
                                                                TasksDataStoreManager.setHandsFreeTaskVoiceEnabled(context, enabled)
                                                            }
                                                        }
                                                    )
                                                    .testTag("hands_free_task_voice_switch_handheld"),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Switch(
                                                    checked = dataStoreConfig.handsFreeTaskVoiceEnabled,
                                                    onCheckedChange = null
                                                )
                                            }
                                        }
                                    }
                                }
                            },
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
                    delay(300L)
                    try {
                        WakeWordVoiceService.resumeAfterUiDictation(context)
                    } catch (_: Exception) {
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("new_task_title_input")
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
                                } catch (_: Exception) {
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("confirm_create_task_button")
                ) {
                    Text("Add Task")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showNewTaskDialog = false
                        coroutineScope.launch {
                            delay(300L)
                            try {
                                WakeWordVoiceService.resumeAfterUiDictation(context)
                            } catch (_: Exception) {
                            }
                        }
                    },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("new_list_name_input")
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
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("confirm_create_list_button")
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showNewListDialog = false },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AutoConvertListenerCard(
    enabled: Boolean,
    geminiRefineEnabled: Boolean,
    telemetry: PrioritizedTaskListenerTelemetry,
    convertedCount: Int,
    pendingQueueCount: Int,
    lastSyncOutcome: String,
    switchTestTag: String,
    compact: Boolean,
    onToggleAutoConvert: (Boolean) -> Unit,
    onToggleGeminiRefinement: (Boolean) -> Unit,
    onFlushQueue: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (enabled) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("auto_convert_listener_card")
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(
                                if (enabled && telemetry.isListening) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outline
                                }
                            )
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.tasks_auto_convert_title),
                            style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!compact) {
                            Text(
                                text = stringResource(R.string.tasks_auto_convert_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .toggleable(
                            value = enabled,
                            role = Role.Switch,
                            onValueChange = onToggleAutoConvert
                        )
                        .testTag(switchTestTag),
                    contentAlignment = Alignment.Center
                ) {
                    Switch(
                        checked = enabled,
                        onCheckedChange = null
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = stringResource(R.string.tasks_listener_stats_format, convertedCount, pendingQueueCount),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .testTag("tasks_listener_stats_badge")
                    )
                }

                FilterChip(
                    selected = geminiRefineEnabled,
                    onClick = { onToggleGeminiRefinement(!geminiRefineEnabled) },
                    label = {
                        Text(
                            text = stringResource(R.string.tasks_gemini_refinement_label),
                            style = MaterialTheme.typography.labelSmall
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("gemini_task_refinement_chip")
                )

                AnimatedVisibility(visible = pendingQueueCount > 0) {
                    OutlinedButton(
                        onClick = onFlushQueue,
                        modifier = Modifier
                            .height(48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("flush_tasks_queue_button")
                    ) {
                        Text(
                            text = stringResource(R.string.tasks_flush_queue_button, pendingQueueCount),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }

            val lastTitle = telemetry.lastConvertedTitle
            if (!lastTitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.tasks_listener_last_converted_format, lastTitle) + " • $lastSyncOutcome",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("tasks_listener_last_converted_text")
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TasksDetailPane(
    selectedListId: String?,
    taskLists: List<GoogleTaskList>,
    tasks: List<GoogleTaskItem>,
    errorMessage: String?,
    requiresPermissionGrant: Boolean,
    isSyncing: Boolean,
    headerContent: (@Composable () -> Unit)? = null,
    onToggleTask: (String) -> Unit,
    onDeleteTask: (String) -> Unit,
    onGrantPermission: () -> Unit,
    onOpenNewTaskDialog: () -> Unit
) {
    val filteredTasks = tasks.filter { selectedListId == null || it.listId == selectedListId }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = if (headerContent != null) 0.dp else 16.dp, vertical = if (headerContent != null) 8.dp else 16.dp)
    ) {
        if (errorMessage != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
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
                            modifier = Modifier
                                .height(48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("grant_tasks_permission_button")
                        ) {
                            Icon(Icons.Default.Security, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Grant Tasks Permission")
                        }
                    }
                }
            }
        }

        AnimatedVisibility(visible = isSyncing) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            )
        }

        if (headerContent == null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val activeListTitle = taskLists.find { it.id == selectedListId }?.title ?: "Tasks in List"
                Text(
                    text = activeListTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Button(
                    onClick = onOpenNewTaskDialog,
                    modifier = Modifier
                        .height(48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("add_task_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Add Task")
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }

        if (filteredTasks.isEmpty() && headerContent == null) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.tasks_empty_list_guidance),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (headerContent != null) {
                    item(key = "handheld_controls_header") {
                        headerContent()
                    }
                    item(key = "handheld_tasks_section_header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp, bottom = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val activeListTitle = taskLists.find { it.id == selectedListId }?.title ?: "Tasks in List"
                            Text(
                                text = activeListTitle,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Button(
                                onClick = onOpenNewTaskDialog,
                                modifier = Modifier
                                    .height(48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("add_task_button")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Add Task")
                            }
                        }
                    }
                }
                if (filteredTasks.isEmpty()) {
                    item(key = "empty_tasks_guidance") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(R.string.tasks_empty_list_guidance),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                items(filteredTasks, key = { task -> "${task.listId}:${task.id}" }) { task ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("task_item_${task.id}"),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        tonalElevation = 1.dp
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val isCompleted = task.status == "completed"
                            Box(
                                modifier = Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .toggleable(
                                        value = isCompleted,
                                        role = Role.Checkbox,
                                        onValueChange = { onToggleTask(task.id) }
                                    )
                                    .testTag("checkbox_${task.id}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Checkbox(
                                    checked = isCompleted,
                                    onCheckedChange = null
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = task.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (task.status == "completed") {
                                        MaterialTheme.colorScheme.outline
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                )
                                if (task.isAutoConvertedFromChat || task.priority != "NORMAL") {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (task.isAutoConvertedFromChat) {
                                            val reasonLabel = TaskConversionReason.fromRaw(task.conversionReason)?.displayLabel
                                            val badgeText = if (reasonLabel != null) {
                                                "${stringResource(R.string.tasks_badge_auto_from_chat)} • $reasonLabel"
                                            } else {
                                                stringResource(R.string.tasks_badge_auto_from_chat)
                                            }
                                            Surface(
                                                shape = MaterialTheme.shapes.small,
                                                color = MaterialTheme.colorScheme.tertiaryContainer
                                            ) {
                                                Text(
                                                    text = badgeText,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                                    modifier = Modifier
                                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                                        .testTag("auto_chat_badge_${task.id}")
                                                )
                                            }
                                        }
                                        if (task.priority == "URGENT" || task.priority == "HIGH") {
                                            val isUrgent = task.priority == "URGENT"
                                            Surface(
                                                shape = MaterialTheme.shapes.small,
                                                color = if (isUrgent) {
                                                    MaterialTheme.colorScheme.errorContainer
                                                } else {
                                                    MaterialTheme.colorScheme.primaryContainer
                                                }
                                            ) {
                                                Text(
                                                    text = task.priority,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (isUrgent) {
                                                        MaterialTheme.colorScheme.onErrorContainer
                                                    } else {
                                                        MaterialTheme.colorScheme.onPrimaryContainer
                                                    },
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                                if (!task.notes.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = task.notes,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (!task.due.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = "Due (UTC): ${task.due} [${task.priority}]",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onDeleteTask(task.id) },
                                modifier = Modifier
                                    .size(48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("delete_task_${task.id}")
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "Delete task",
                                    tint = MaterialTheme.colorScheme.error
                                )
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
    } catch (_: Exception) {
    }
}
