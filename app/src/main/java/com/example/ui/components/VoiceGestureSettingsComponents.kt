package com.example.ui.components

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.example.data.model.ChatSession
import com.example.voice.VoiceGestureManager
import com.example.voice.VoiceGestureShortcut
import com.example.voice.VoiceGestureActionType
import androidx.compose.foundation.clickable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceGestureSettingsCard(
    modifier: Modifier = Modifier,
    availableChats: List<ChatSession> = emptyList()
) {
    val context = LocalContext.current
    val isMasterEnabled by VoiceGestureManager.isMasterEnabled.collectAsState()
    val shortcuts by VoiceGestureManager.shortcuts.collectAsState()
    var showAddDialog by remember { mutableStateOf(false) }
    var editShortcut by remember { mutableStateOf<VoiceGestureShortcut?>(null) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.RecordVoiceOver,
                        contentDescription = "Voice Gestures",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                    Column {
                        Text(
                            text = "Customizable Voice Gestures",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Trigger app actions with vocal commands",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = isMasterEnabled,
                    onCheckedChange = { VoiceGestureManager.setMasterEnabled(context, it) }
                )
            }

            if (isMasterEnabled) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Configured Shortcuts (${shortcuts.size})",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary
                    )
                    TextButton(onClick = { showAddDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Add Shortcut")
                    }
                }

                if (shortcuts.isEmpty()) {
                    // Empty state illustration and message when no shortcuts assigned yet
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(28.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MicOff,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                            Text(
                                text = "No Custom Voice Gestures Yet",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Create custom vocal trigger phrases to execute actions hands-free instantly.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                            Button(
                                onClick = { showAddDialog = true },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Add First Gesture")
                            }
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (sc in shortcuts) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "\"${sc.triggerPhrase}\"",
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                                        )
                                        Text(
                                            text = if (sc.actionType == VoiceGestureActionType.OPEN_CHAT_AND_DICTATE) {
                                                val chatLabel = sc.targetChatTitle?.takeIf { it.isNotBlank() }
                                                    ?: sc.targetChatId?.let { id -> "Chat #$id" }
                                                    ?: "Active/Default Chat"
                                                "Action: Switch to \"$chatLabel\" & Dictate"
                                            } else {
                                                "Action: ${sc.actionType.name}"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (sc.actionType == VoiceGestureActionType.OPEN_CHAT_AND_DICTATE) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        IconButton(
                                            onClick = { editShortcut = sc },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        ) {
                                            Icon(Icons.Default.Edit, contentDescription = "Edit", modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                        }
                                        IconButton(
                                            onClick = {
                                                val updated = shortcuts.filter { it.id != sc.id }
                                                VoiceGestureManager.saveShortcuts(context, updated)
                                                Toast.makeText(context, "Shortcut removed", Toast.LENGTH_SHORT).show()
                                            },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        ) {
                                            Icon(Icons.Default.Delete, contentDescription = "Delete", modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                                        }
                                        Switch(
                                            checked = sc.isEnabled,
                                            onCheckedChange = { checked ->
                                                val updated = shortcuts.map { if (it.id == sc.id) it.copy(isEnabled = checked) else it }
                                                VoiceGestureManager.saveShortcuts(context, updated)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog || editShortcut != null) {
        var phraseInput by remember(editShortcut) { mutableStateOf(editShortcut?.triggerPhrase ?: "") }
        var selectedAction by remember(editShortcut) { mutableStateOf(editShortcut?.actionType ?: VoiceGestureActionType.CUSTOM_ACTION) }
        var selectedChatId by remember(editShortcut, availableChats) {
            mutableStateOf(
                editShortcut?.targetChatId
                    ?: availableChats.firstOrNull { it.isDefaultWakeChat }?.id
                    ?: availableChats.firstOrNull()?.id
            )
        }
        var selectedChatTitle by remember(editShortcut, availableChats) {
            mutableStateOf(
                editShortcut?.targetChatTitle
                    ?: availableChats.firstOrNull { it.id == selectedChatId }?.title
            )
        }
        var chatPickerQuery by remember(editShortcut) { mutableStateOf("") }
        var validationError by remember { mutableStateOf<String?>(null) }
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

        ModalBottomSheet(
            onDismissRequest = {
                showAddDialog = false
                editShortcut = null
                validationError = null
            },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (editShortcut == null) "Add Custom Voice Gesture" else "Edit Voice Gesture",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    IconButton(onClick = {
                        showAddDialog = false
                        editShortcut = null
                        validationError = null
                    }) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                Text(
                    text = "Specify a spoken trigger phrase and map it to an action. Stored locally in SharedPreferences JSON without modifying database schemas.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = phraseInput,
                    onValueChange = {
                        phraseInput = it
                        validationError = null
                    },
                    label = { Text("Spoken Trigger Phrase (e.g. summarize my notes)") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    isError = validationError != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("voice_gesture_phrase_input")
                )

                // Quick suggestion chips
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Quick Suggestions",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (suggestion in listOf("summarize notes", "clear chat", "toggle ai mode")) {
                            AssistChip(
                                onClick = {
                                    phraseInput = suggestion
                                    validationError = null
                                },
                                label = { Text(suggestion) },
                                modifier = Modifier.defaultMinSize(minHeight = 32.dp)
                            )
                        }
                    }
                }

                // Inline Error Banner if validation failed
                if (validationError != null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = validationError!!,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }

                Text(
                    text = "Target Action Type",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (action in VoiceGestureActionType.values()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selectedAction == action) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                            else MaterialTheme.colorScheme.surface,
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                if (selectedAction == action) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clickable {
                                    selectedAction = action
                                    validationError = null
                                    if (action == VoiceGestureActionType.OPEN_CHAT_AND_DICTATE && selectedChatId == null && availableChats.isNotEmpty()) {
                                        val fallbackChat = availableChats.firstOrNull { it.isDefaultWakeChat } ?: availableChats.first()
                                        selectedChatId = fallbackChat.id
                                        selectedChatTitle = fallbackChat.title
                                    }
                                }
                                .testTag("voice_gesture_action_${action.name.lowercase(Locale.US)}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = when (action) {
                                            VoiceGestureActionType.OPEN_CHAT_AND_DICTATE -> "Open Chat Thread & Dictate"
                                            VoiceGestureActionType.CUSTOM_ACTION -> "Custom Action / Prompt"
                                            VoiceGestureActionType.CLEAR_DASHBOARD -> "Clear Chat Dashboard"
                                            VoiceGestureActionType.TOGGLE_OFFLINE_ONLINE_AI -> "Toggle Offline / Online AI"
                                        },
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Text(
                                        text = when (action) {
                                            VoiceGestureActionType.CUSTOM_ACTION -> "Triggers custom assistant action or LLM prompt dispatch"
                                            VoiceGestureActionType.CLEAR_DASHBOARD -> "Clears active conversation chat history"
                                            VoiceGestureActionType.TOGGLE_OFFLINE_ONLINE_AI -> "Switches between online and offline Gemini AI processing modes"
                                            VoiceGestureActionType.OPEN_CHAT_AND_DICTATE -> "Switches focus to a bound chat thread and starts live dictation immediately"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                RadioButton(
                                    selected = selectedAction == action,
                                    onClick = {
                                        selectedAction = action
                                        validationError = null
                                    }
                                )
                            }
                        }
                    }
                }

                if (selectedAction == VoiceGestureActionType.OPEN_CHAT_AND_DICTATE) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Text(
                        text = "Bound Target Chat Thread",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (availableChats.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "No saved chat threads available yet. Create a chat first to bind this voice shortcut.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    } else {
                        OutlinedTextField(
                            value = chatPickerQuery,
                            onValueChange = { chatPickerQuery = it },
                            placeholder = { Text("Filter chat threads…") },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("voice_gesture_chat_picker_search")
                        )
                        val matchingChats = remember(availableChats, chatPickerQuery) {
                            val q = chatPickerQuery.trim()
                            if (q.isEmpty()) availableChats else availableChats.filter {
                                it.title.contains(q, ignoreCase = true) ||
                                    it.wakeWord.contains(q, ignoreCase = true) ||
                                    it.category.contains(q, ignoreCase = true)
                            }
                        }
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("voice_gesture_chat_picker_list")
                        ) {
                            matchingChats.take(8).forEach { chat ->
                                val isChatSelected = selectedChatId == chat.id
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isChatSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                    else MaterialTheme.colorScheme.surface,
                                    border = androidx.compose.foundation.BorderStroke(
                                        width = if (isChatSelected) 1.5.dp else 1.dp,
                                        color = if (isChatSelected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable {
                                            selectedChatId = chat.id
                                            selectedChatTitle = chat.title
                                            validationError = null
                                        }
                                        .testTag("voice_gesture_chat_option_${chat.id}")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = chat.title,
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                            )
                                            Text(
                                                text = "${chat.category} • Wake: \"${chat.wakeWord}\"",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        RadioButton(
                                            selected = isChatSelected,
                                            onClick = {
                                                selectedChatId = chat.id
                                                selectedChatTitle = chat.title
                                                validationError = null
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            showAddDialog = false
                            editShortcut = null
                            validationError = null
                        },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                    ) {
                        Text("Cancel")
                    }

                    Button(
                        onClick = {
                            val trimmedPhrase = phraseInput.trim()
                            if (trimmedPhrase.isEmpty()) {
                                validationError = "Trigger phrase cannot be empty."
                                return@Button
                            }

                            if (selectedAction == VoiceGestureActionType.OPEN_CHAT_AND_DICTATE &&
                                availableChats.isNotEmpty() &&
                                (selectedChatId == null || selectedChatId!! <= 0L)
                            ) {
                                validationError = "Please select a target chat thread for this voice shortcut."
                                return@Button
                            }

                            // Check duplicate against existing shortcuts (case-insensitive, excluding current editing shortcut)
                            val isDuplicate = shortcuts.any { sc ->
                                sc.triggerPhrase.equals(trimmedPhrase, ignoreCase = true) &&
                                        (editShortcut == null || sc.id != editShortcut!!.id)
                            }

                            if (isDuplicate) {
                                validationError = "A gesture with this trigger phrase already exists."
                                return@Button
                            }

                            val boundChatId = if (selectedAction == VoiceGestureActionType.OPEN_CHAT_AND_DICTATE) selectedChatId else null
                            val boundChatTitle = if (selectedAction == VoiceGestureActionType.OPEN_CHAT_AND_DICTATE) {
                                selectedChatTitle ?: availableChats.firstOrNull { it.id == boundChatId }?.title
                            } else {
                                null
                            }

                            val current = shortcuts.toMutableList()
                            if (editShortcut != null) {
                                val idx = current.indexOfFirst { it.id == editShortcut!!.id }
                                if (idx >= 0) {
                                    current[idx] = current[idx].copy(
                                        triggerPhrase = trimmedPhrase,
                                        actionType = selectedAction,
                                        targetChatId = boundChatId,
                                        targetChatTitle = boundChatTitle
                                    )
                                }
                            } else {
                                val newId = System.currentTimeMillis().toString()
                                current.add(
                                    VoiceGestureShortcut(
                                        id = newId,
                                        triggerPhrase = trimmedPhrase,
                                        actionType = selectedAction,
                                        isEnabled = true,
                                        targetChatId = boundChatId,
                                        targetChatTitle = boundChatTitle
                                    )
                                )
                            }
                            VoiceGestureManager.saveShortcuts(context, current)
                            showAddDialog = false
                            editShortcut = null
                            validationError = null
                            Toast.makeText(context, "Voice gesture successfully saved!", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("save_voice_gesture_button")
                    ) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Save Gesture")
                    }
                }
            }
        }
    }
}

@Composable
fun VoiceGestureLogCard(
    onExportTxt: () -> Unit,
    onExportMd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val logs by VoiceGestureManager.reactionLogs.collectAsState()
    var showSnippetPreview by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var showClearConfirmation by remember { mutableStateOf(false) }
    var isExporting by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()

    val filteredLogs = remember(logs, searchQuery) {
        if (searchQuery.isBlank()) logs
        else logs.filter { log ->
            val timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(log.timestamp))
            log.commandPhrase.contains(searchQuery, ignoreCase = true) ||
            log.actionExecuted.contains(searchQuery, ignoreCase = true) ||
            timeStr.contains(searchQuery, ignoreCase = true) ||
            log.details.contains(searchQuery, ignoreCase = true)
        }
    }

    if (showClearConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearConfirmation = false },
            title = { Text("Clear Reaction Logs") },
            text = { Text("Are you sure you want to clear all voice gesture reaction logs? This cannot be undone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        VoiceGestureManager.clearLogs(context)
                        showClearConfirmation = false
                        Toast.makeText(context, "Voice gesture logs cleared", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.testTag("confirm_clear_logs_button")
                ) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmation = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (isExporting) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("export_progress_indicator")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.List,
                        contentDescription = "Voice Gesture Logs",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                    Column {
                        Text(
                            text = "Voice Gesture Reaction Logs",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "${logs.size} recorded reactions (Max 100 ring buffer)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = { showClearConfirmation = true },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("clear_logs_button")
                ) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = "Clear Logs", tint = MaterialTheme.colorScheme.error)
                }
            }

            // Top Search Input Field
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search logs by phrase, action, time...", style = MaterialTheme.typography.bodySmall) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(
                            onClick = { searchQuery = "" },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("clear_search_button")
                        ) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear search", modifier = Modifier.size(18.dp))
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("voice_gesture_search_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val txt = VoiceGestureManager.exportLogsAsTxt()
                        val copied = com.example.util.ClipboardHelper.copyPlainText(
                            context = context,
                            label = "Voice Gesture Logs",
                            text = txt,
                            toastMessage = "Logs copied to clipboard"
                        )
                        if (!copied) {
                            Toast.makeText(context, "No voice gesture logs to copy", Toast.LENGTH_SHORT).show()
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("copy_logs_button")
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("Copy", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = {
                        isExporting = true
                        coroutineScope.launch(Dispatchers.IO) {
                            runCatching {
                                delay(300)
                                VoiceGestureManager.exportLogsAsTxt()
                            }.onSuccess {
                                withContext(Dispatchers.Main) {
                                    isExporting = false
                                    onExportTxt()
                                    Toast.makeText(context, "SAF Export ready", Toast.LENGTH_SHORT).show()
                                }
                            }.onFailure {
                                withContext(Dispatchers.Main) {
                                    isExporting = false
                                }
                            }
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("export_txt_button")
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("TXT", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = {
                        isExporting = true
                        coroutineScope.launch(Dispatchers.IO) {
                            runCatching {
                                delay(300)
                                VoiceGestureManager.exportLogsAsMd()
                            }.onSuccess {
                                withContext(Dispatchers.Main) {
                                    isExporting = false
                                    onExportMd()
                                    Toast.makeText(context, "SAF Export ready", Toast.LENGTH_SHORT).show()
                                }
                            }.onFailure {
                                withContext(Dispatchers.Main) {
                                    isExporting = false
                                }
                            }
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("export_md_button")
                ) {
                    Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("MD", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = {
                        isExporting = true
                        coroutineScope.launch(Dispatchers.IO) {
                            runCatching {
                                val sharedDir = File(context.cacheDir, "shared_logs")
                                if (!sharedDir.exists()) sharedDir.mkdirs()
                                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                                val file = File(sharedDir, "gemi_voice_gesture_logs_$stamp.md")
                                file.writeText(VoiceGestureManager.exportLogsAsMd())
                                val uri = androidx.core.content.FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file
                                )
                                withContext(Dispatchers.Main) {
                                    isExporting = false
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/markdown"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(intent, "Share Voice Gesture Logs"))
                                    Toast.makeText(context, "Share sheet invoked", Toast.LENGTH_SHORT).show()
                                }
                            }.onFailure { e ->
                                withContext(Dispatchers.Main) {
                                    isExporting = false
                                    Toast.makeText(context, "Share failed: ${e.message}", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("share_logs_button")
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("Share", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }

            // Snippet Preview Accordion Toggle
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showSnippetPreview = !showSnippetPreview }
                    .testTag("snippet_preview_toggle")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Visibility,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = if (showSnippetPreview) "Hide Log Snippet Preview" else "Preview Latest Log Snippet (5 entries)",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }
                    Icon(
                        imageVector = if (showSnippetPreview) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (showSnippetPreview) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Formatted Snippet (Pre-Export Preview):",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                        val snippetLogs = logs.takeLast(5).reversed()
                        if (snippetLogs.isEmpty()) {
                            Text("No logs available for preview.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            snippetLogs.forEach { log ->
                                val timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(log.timestamp))
                                Text(
                                    text = "• [$timeStr] ${log.actionExecuted} (${if (log.success) "SUCCESS" else "FAIL"}): \"${log.commandPhrase}\"",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            if (filteredLogs.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (searchQuery.isNotBlank()) "No matching voice gesture logs found." else "No voice gesture reactions logged yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                ) {
                    androidx.compose.foundation.lazy.LazyColumn(
                        modifier = Modifier
                            .padding(10.dp)
                            .testTag("voice_gesture_logs_list"),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(
                            items = filteredLogs,
                            key = { log -> "${log.timestamp}_${log.commandPhrase.hashCode()}" }
                        ) { log ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        if (log.success) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                                        else MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f),
                                        RoundedCornerShape(8.dp)
                                    )
                                    .padding(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = log.actionExecuted,
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = if (log.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                    )
                                    Text(
                                        text = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(log.timestamp)),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = "Phrase: \"${log.commandPhrase}\" • ${log.details}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
