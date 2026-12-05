package com.example.ui.components

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.model.ChatSession
import com.example.util.AppSettingsManager
import com.example.util.WakeWordDataStoreManager
import com.example.voice.LocalKeywordSpotterEngine
import com.example.voice.WakeWordRoutingEngine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * Self-contained Material 3 Settings card allowing users to enter a custom wake word string,
 * choose a specific conversation from their full chat history, and persist the association
 * locally in Jetpack DataStore ([WakeWordDataStoreManager]) and [AppSettingsManager].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomWakeWordConversationCard(
    chats: List<ChatSession>,
    savedWakeWordPhrase: String? = null,
    savedTargetChatId: Long? = null,
    wakeWordSensitivity: Float = WakeWordDataStoreManager.DEFAULT_WAKE_WORD_SENSITIVITY,
    onSaveAssociation: ((phrase: String, targetChatId: Long?) -> Unit)? = null,
    onResetAssociation: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(context) {
        AppSettingsManager.ensureInitialized(context)
    }

    val activeChats = remember(chats) {
        chats.filter { !it.isDeleted }
            .sortedWith(
                compareByDescending<ChatSession> { it.isDefaultWakeChat }
                    .thenByDescending { it.isPinned }
                    .thenByDescending { it.lastUpdatedAt }
                    .thenBy { it.id }
            )
    }

    val globalPhrase by AppSettingsManager.customWakeWordPhrase.collectAsState()
    val globalTargetChatId by AppSettingsManager.customWakeWordTargetChatId.collectAsState()
    val globalTargetChatTitle by AppSettingsManager.customWakeWordTargetChatTitle.collectAsState()

    val dataStoreConfigFlow = remember(context) {
        WakeWordDataStoreManager.observeCustomWakeWordConfig(context)
    }
    val dataStoreConfig by dataStoreConfigFlow.collectAsState(
        initial = WakeWordDataStoreManager.customWakeWordConfigState.value
    )

    val persistedPhrase = remember(savedWakeWordPhrase, dataStoreConfig.phrase, globalPhrase) {
        savedWakeWordPhrase?.trim()?.takeIf { it.isNotBlank() }
            ?: dataStoreConfig.phrase.trim().takeIf { it.isNotBlank() }
            ?: globalPhrase.trim().ifBlank { AppSettingsManager.DEFAULT_CUSTOM_WAKE_WORD_PHRASE }
    }

    val persistedChatId = remember(
        savedTargetChatId,
        dataStoreConfig.targetChatId,
        globalTargetChatId,
        activeChats
    ) {
        savedTargetChatId?.takeIf { id -> id > 0L && activeChats.any { it.id == id } }
            ?: dataStoreConfig.targetChatId?.takeIf { id -> id > 0L && (activeChats.isEmpty() || activeChats.any { it.id == id }) }
            ?: globalTargetChatId?.takeIf { id -> id > 0L && (activeChats.isEmpty() || activeChats.any { it.id == id }) }
            ?: activeChats.firstOrNull { it.isDefaultWakeChat }?.id
            ?: activeChats.firstOrNull()?.id
    }

    var draftPhrase by rememberSaveable(persistedPhrase) { mutableStateOf(persistedPhrase) }
    var selectedChatId by rememberSaveable(persistedChatId) { mutableStateOf(persistedChatId ?: 0L) }
    var hasLocalPhraseEdit by rememberSaveable { mutableStateOf(false) }
    var hasLocalChatSelection by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(persistedPhrase) {
        if (!hasLocalPhraseEdit && draftPhrase != persistedPhrase) {
            draftPhrase = persistedPhrase
        }
    }
    LaunchedEffect(persistedChatId) {
        if (!hasLocalChatSelection && persistedChatId != null && selectedChatId != persistedChatId) {
            selectedChatId = persistedChatId
        }
    }

    var showChatPickerDialog by rememberSaveable { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }
    var confirmationBanner by remember { mutableStateOf<String?>(null) }

    val selectedChat = remember(activeChats, selectedChatId) {
        activeChats.firstOrNull { it.id == selectedChatId }
            ?: activeChats.firstOrNull { it.isDefaultWakeChat }
            ?: activeChats.firstOrNull()
    }
    val persistedChatTitle = remember(activeChats, dataStoreConfig.targetChatId, dataStoreConfig.targetChatTitle, globalTargetChatId, globalTargetChatTitle) {
        val activeId = savedTargetChatId ?: dataStoreConfig.targetChatId ?: globalTargetChatId
        activeChats.firstOrNull { it.id == activeId }?.title
            ?: dataStoreConfig.targetChatTitle?.takeIf { it.isNotBlank() }
            ?: globalTargetChatTitle?.takeIf { it.isNotBlank() }
            ?: activeChats.firstOrNull { it.isDefaultWakeChat }?.title
            ?: activeChats.firstOrNull()?.title
    }

    val quickSuggestions = remember { WakeWordRoutingEngine.COMMON_WAKE_WORD_SUGGESTIONS }
    val dateFormatter = remember { SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_wake_assoc_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.38f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.RecordVoiceOver,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.wake_assoc_card_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = stringResource(R.string.wake_assoc_card_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Live Persisted Association Summary Pill
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = buildString {
                                append("Saved: \"")
                                append(persistedPhrase)
                                append("\"")
                                if (!persistedChatTitle.isNullOrBlank()) {
                                    append(" → ")
                                    append(persistedChatTitle)
                                }
                            },
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("wake_assoc_active_summary")
                        )
                    }
                }
            }

            // Custom Wake Word Phrase Input
            OutlinedTextField(
                value = draftPhrase,
                onValueChange = { updated ->
                    draftPhrase = updated
                    hasLocalPhraseEdit = true
                    validationError = null
                    confirmationBanner = null
                },
                label = { Text(stringResource(R.string.wake_assoc_phrase_label)) },
                placeholder = { Text(stringResource(R.string.wake_assoc_phrase_placeholder)) },
                singleLine = true,
                isError = validationError != null,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Hearing,
                        contentDescription = null
                    )
                },
                trailingIcon = {
                    if (draftPhrase.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                draftPhrase = ""
                                hasLocalPhraseEdit = true
                                validationError = null
                                confirmationBanner = null
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("wake_assoc_phrase_clear_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.wake_assoc_phrase_clear_cd)
                            )
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("wake_assoc_phrase_input")
            )

            // Quick Phrase Presets
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.wake_assoc_suggestions_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    quickSuggestions.forEach { suggestion ->
                        val slug = suggestion.lowercase(Locale.US).replace(" ", "_")
                        val isSelected = draftPhrase.trim().equals(suggestion, ignoreCase = true)
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                draftPhrase = suggestion
                                hasLocalPhraseEdit = true
                                validationError = null
                                confirmationBanner = null
                            },
                            label = {
                                Text(
                                    text = suggestion,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("wake_assoc_suggestion_chip_$slug")
                        )
                    }
                }
            }

            // Associated Conversation From History Selector
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = stringResource(R.string.wake_assoc_chat_label),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface
                )

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (selectedChat != null) {
                            MaterialTheme.colorScheme.outline
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 56.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(enabled = activeChats.isNotEmpty()) {
                            showChatPickerDialog = true
                        }
                        .testTag("wake_assoc_chat_selector_button")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.History,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = selectedChat?.title
                                        ?: stringResource(R.string.wake_assoc_no_chats_empty),
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = if (selectedChat != null) FontWeight.SemiBold else FontWeight.Normal
                                    ),
                                    color = if (selectedChat != null) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("wake_assoc_selected_chat_title")
                                )
                                if (selectedChat != null) {
                                    Text(
                                        text = buildString {
                                            if (selectedChat.lastUpdatedAt > 0L) {
                                                append("Updated ")
                                                append(dateFormatter.format(Date(selectedChat.lastUpdatedAt)))
                                            } else {
                                                append("Conversation #${selectedChat.id}")
                                            }
                                            if (selectedChat.wakeWord.isNotBlank()) {
                                                append(" • \"${selectedChat.wakeWord}\"")
                                            }
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        if (activeChats.isNotEmpty()) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = stringResource(R.string.wake_assoc_chat_picker_title),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (validationError != null) {
                Text(
                    text = validationError!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("wake_assoc_validation_error")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        val cleanedPhrase = com.example.voice.WakePhraseValidationEngine.cleanDisplayPhrase(draftPhrase)
                        if (!com.example.voice.WakePhraseValidationEngine.isValidSpeechPhrase(cleanedPhrase)) {
                            validationError = context.getString(R.string.wake_assoc_error_short_phrase)
                            return@Button
                        }
                        if (activeChats.isNotEmpty() && selectedChat == null) {
                            validationError = context.getString(R.string.wake_assoc_error_no_chat)
                            return@Button
                        }

                        val previousSavedPhrase = persistedPhrase
                        val targetId = selectedChat?.id?.takeIf { it > 0L }
                        val targetTitle = selectedChat?.title ?: "Default Chat"
                        val coercedSensitivity = wakeWordSensitivity.coerceIn(0.50f, 0.98f)

                        validationError = null
                        draftPhrase = cleanedPhrase
                        hasLocalPhraseEdit = false
                        hasLocalChatSelection = false

                        AppSettingsManager.saveCustomWakeWordPhrase(
                            context = context,
                            phrase = cleanedPhrase,
                            chatId = targetId,
                            sensitivity = coercedSensitivity,
                            chatTitle = selectedChat?.title
                        )
                        coroutineScope.launch {
                            WakeWordDataStoreManager.saveCustomWakeWord(
                                context = context,
                                phrase = cleanedPhrase,
                                chatId = targetId,
                                sensitivity = coercedSensitivity,
                                chatTitle = selectedChat?.title
                            )
                        }
                        LocalKeywordSpotterEngine.syncConfiguration(
                            customWakePhrase = cleanedPhrase,
                            sensitivityThreshold = coercedSensitivity,
                            targetChatId = targetId,
                            targetChatTitle = selectedChat?.title
                        )
                        onSaveAssociation?.invoke(cleanedPhrase, targetId)
                        com.example.voice.WakeWordTrainerCoordinator.openTrainerIfPhraseChanged(
                            context = context,
                            previousPhrase = previousSavedPhrase,
                            candidatePhrase = cleanedPhrase,
                            chatId = targetId,
                            chatTitle = selectedChat?.title,
                            previousSensitivity = coercedSensitivity,
                            entrySource = "wake_assoc_card"
                        )

                        confirmationBanner = context.getString(
                            R.string.wake_assoc_saved_banner,
                            cleanedPhrase,
                            targetTitle
                        )
                        runCatching {
                            Toast.makeText(
                                context,
                                confirmationBanner,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("wake_assoc_save_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.wake_assoc_save_button),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                OutlinedButton(
                    onClick = {
                        validationError = null
                        hasLocalPhraseEdit = false
                        hasLocalChatSelection = false
                        val defaultPhrase = AppSettingsManager.DEFAULT_CUSTOM_WAKE_WORD_PHRASE
                        draftPhrase = defaultPhrase
                        val fallbackId = activeChats.firstOrNull { it.isDefaultWakeChat }?.id
                            ?: activeChats.firstOrNull()?.id
                            ?: 0L
                        selectedChatId = fallbackId

                        AppSettingsManager.resetCustomWakeWordPhrase(context)
                        coroutineScope.launch {
                            WakeWordDataStoreManager.resetCustomWakeWord(context)
                        }
                        onResetAssociation?.invoke()

                        confirmationBanner = context.getString(
                            R.string.wake_assoc_reset_banner,
                            defaultPhrase
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("wake_assoc_reset_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.wake_assoc_reset_button))
                }
            }

            AnimatedVisibility(visible = confirmationBanner != null) {
                if (confirmationBanner != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = confirmationBanner!!,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.testTag("wake_assoc_saved_banner")
                            )
                        }
                    }
                }
            }
        }
    }

    if (showChatPickerDialog) {
        ConversationHistoryPickerDialog(
            chats = activeChats,
            selectedChatId = selectedChat?.id,
            onSelectChat = { chosen ->
                selectedChatId = chosen.id
                hasLocalChatSelection = true
                validationError = null
                confirmationBanner = null
                showChatPickerDialog = false
            },
            onDismiss = { showChatPickerDialog = false }
        )
    }
}

/**
 * Searchable modal dialog listing all active conversations from history so the user can pick any
 * past thread regardless of history length.
 */
@Composable
fun ConversationHistoryPickerDialog(
    chats: List<ChatSession>,
    selectedChatId: Long?,
    onSelectChat: (ChatSession) -> Unit,
    onDismiss: () -> Unit
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val dateFormatter = remember { SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()) }

    val filteredChats = remember(chats, searchQuery) {
        val q = searchQuery.trim().lowercase(Locale.US)
        if (q.isEmpty()) {
            chats
        } else {
            chats.filter { chat ->
                chat.title.lowercase(Locale.US).contains(q) ||
                    chat.wakeWord.lowercase(Locale.US).contains(q)
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .padding(horizontal = 20.dp, vertical = 24.dp)
                .testTag("wake_assoc_chat_picker_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.History,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.wake_assoc_chat_picker_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text(stringResource(R.string.wake_assoc_chat_search_placeholder)) },
                    singleLine = true,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null
                        )
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { searchQuery = "" },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("wake_assoc_chat_search_clear")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Clear,
                                    contentDescription = stringResource(R.string.wake_assoc_chat_search_clear_cd)
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("wake_assoc_chat_search_input")
                )

                if (chats.isEmpty()) {
                    Text(
                        text = stringResource(R.string.wake_assoc_no_chats_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(vertical = 12.dp)
                            .testTag("wake_assoc_no_chats_message")
                    )
                } else if (filteredChats.isEmpty()) {
                    Text(
                        text = stringResource(R.string.wake_assoc_no_search_matches, searchQuery.trim()),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(280.dp)
                            .testTag("wake_assoc_chat_picker_list"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(vertical = 2.dp)
                    ) {
                        items(
                            items = filteredChats,
                            key = { it.id }
                        ) { chatItem ->
                            val isSelected = chatItem.id == selectedChatId
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
                                },
                                border = BorderStroke(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                                    }
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 56.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onSelectChat(chatItem) }
                                    .testTag("wake_assoc_chat_option_${chatItem.id}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = chatItem.title,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold
                                            ),
                                            color = if (isSelected) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = buildString {
                                                if (chatItem.lastUpdatedAt > 0L) {
                                                    append(dateFormatter.format(Date(chatItem.lastUpdatedAt)))
                                                } else {
                                                    append("Chat #${chatItem.id}")
                                                }
                                                if (chatItem.wakeWord.isNotBlank()) {
                                                    append(" • Wake: \"${chatItem.wakeWord}\"")
                                                }
                                                if (chatItem.isDefaultWakeChat) {
                                                    append(" • Default")
                                                }
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isSelected) {
                                                MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (isSelected) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Icon(
                                            imageVector = Icons.Default.CheckCircle,
                                            contentDescription = "Selected conversation",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("wake_assoc_chat_picker_close_button")
                    ) {
                        Text(stringResource(R.string.wake_assoc_close_picker_button))
                    }
                }
            }
        }
    }
}
