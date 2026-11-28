package com.example.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.repository.VoiceBookmarkSaveResult
import com.example.ui.components.TopBarVoiceActivityBadge
import com.example.voice.CustomWakeTriggerEntity
import com.example.voice.PinnedTurnOption
import com.example.voice.TriggerPhraseValidationResult
import com.example.voice.TriggerPhraseValidator
import com.example.voice.VoiceActivityIndicatorState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

object VoiceBookmarkUiDefaults {
    const val SPEECH_INPUT_SILENCE_TIMEOUT_MS = 2000L
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VoiceBookmarksSettingsScreen(
    triggers: List<CustomWakeTriggerEntity>,
    pinnedTurnOptions: List<PinnedTurnOption>,
    onValidatePhrase: (rawPhrase: String, editingTriggerId: String?) -> TriggerPhraseValidationResult,
    onSaveTrigger: suspend (
        id: String?,
        rawPhrase: String,
        targetConversationId: String,
        targetTurnId: String,
        label: String,
        isEnabled: Boolean
    ) -> VoiceBookmarkSaveResult,
    onToggleTriggerEnabled: (triggerId: String, enabled: Boolean) -> Unit,
    onDeleteTrigger: (triggerId: String, onDeleted: (CustomWakeTriggerEntity?) -> Unit) -> Unit,
    onRestoreTrigger: (CustomWakeTriggerEntity) -> Unit,
    onBack: () -> Unit,
    onJumpToBookmark: (conversationId: Long, turnId: Long) -> Unit = { _, _ -> },
    isVoiceToTextActive: Boolean = false,
    voiceToTextLiveTranscript: String = "",
    onStartVoiceCapture: (onResult: (String) -> Unit) -> Boolean = { false },
    onStopVoiceCapture: (flushResult: Boolean) -> Unit = {},
    hasRecordAudioPermission: Boolean = true,
    onRequestAudioPermission: () -> Unit = {},
    voiceActivityState: VoiceActivityIndicatorState? = null,
    onToggleActivityListening: (() -> Unit)? = null,
    onCancelPendingActivityConfirmation: () -> Unit = {},
    speechSilenceTimeoutMs: Long = VoiceBookmarkUiDefaults.SPEECH_INPUT_SILENCE_TIMEOUT_MS,
    modifier: Modifier = Modifier
) {
    BackHandler { onBack() }

    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val haptic = LocalHapticFeedback.current

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showAddOrEditDialog by remember { mutableStateOf(false) }
    var editingTrigger by remember { mutableStateOf<CustomWakeTriggerEntity?>(null) }

    val pinnedOptionByTurnKey = remember(pinnedTurnOptions) {
        pinnedTurnOptions.associateBy { "${it.conversationId}:${it.turnId}" }
    }

    val filteredTriggers = remember(triggers, searchQuery, pinnedOptionByTurnKey) {
        val clean = searchQuery.trim().lowercase(Locale.US)
        if (clean.isEmpty()) {
            triggers
        } else {
            val tokens = clean.split(Regex("\\s+")).filter { it.isNotBlank() }
            triggers.filter { item ->
                val option = pinnedOptionByTurnKey["${item.targetConversationId}:${item.targetTurnId}"]
                val hay = buildString {
                    append(item.normalizedPhrase).append(' ')
                    append(item.label).append(' ')
                    append(option?.conversationTitle.orEmpty()).append(' ')
                    append(option?.snippet.orEmpty())
                }.lowercase(Locale.US)
                tokens.all { hay.contains(it) }
            }
        }
    }

    val enabledCount = remember(triggers) { triggers.count { it.isEnabled && !it.isOrphaned } }
    val orphanedCount = remember(triggers) { triggers.count { it.isOrphaned } }
    val undoActionLabel = stringResource(R.string.voice_bookmarks_undo_action)

    val triggerSwipeDelete: (CustomWakeTriggerEntity) -> Unit = { target ->
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        onDeleteTrigger(target.id) { removed ->
            val undoItem = removed ?: target
            coroutineScope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                val res = snackbarHostState.showSnackbar(
                    message = "Deleted bookmark \"${undoItem.label}\"",
                    actionLabel = undoActionLabel,
                    withDismissAction = true,
                    duration = SnackbarDuration.Short
                )
                if (res == SnackbarResult.ActionPerformed) {
                    onRestoreTrigger(undoItem)
                }
            }
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("voice_bookmarks_settings_screen"),
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.voice_bookmarks_screen_title),
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.voice_bookmarks_screen_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    val backCd = stringResource(R.string.voice_bookmarks_back_cd)
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .semantics { contentDescription = backCd }
                            .testTag("voice_bookmarks_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = backCd
                        )
                    }
                },
                actions = {
                    if (voiceActivityState != null) {
                        TopBarVoiceActivityBadge(
                            activityState = voiceActivityState,
                            onToggleListening = { onToggleActivityListening?.invoke() },
                            onCancelPendingConfirmation = onCancelPendingActivityConfirmation,
                            modifier = Modifier.padding(end = 8.dp)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    editingTrigger = null
                    showAddOrEditDialog = true
                },
                modifier = Modifier
                    .navigationBarsPadding()
                    .minimumInteractiveComponentSize()
                    .testTag("voice_bookmarks_add_fab"),
                icon = {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null
                    )
                },
                text = {
                    Text(stringResource(R.string.voice_bookmarks_add_button))
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 600.dp)
                    .navigationBarsPadding()
                    .testTag("voice_bookmarks_list"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "vb_summary_header") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.32f)
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Bookmark,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.voice_bookmarks_gateway_title),
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Text(
                                        text = stringResource(R.string.voice_bookmarks_gateway_subtitle),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                StatusMetricPill(
                                    label = "$enabledCount active",
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                StatusMetricPill(
                                    label = "${pinnedTurnOptions.size} pinned turns",
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    contentColor = MaterialTheme.colorScheme.onSurface
                                )
                                if (orphanedCount > 0) {
                                    StatusMetricPill(
                                        label = "$orphanedCount orphaned",
                                        containerColor = MaterialTheme.colorScheme.errorContainer,
                                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }
                    }
                }

                if (triggers.isNotEmpty()) {
                    item(key = "vb_search_bar") {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            leadingIcon = {
                                Icon(Icons.Default.Search, contentDescription = null)
                            },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(
                                        onClick = { searchQuery = "" },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Clear,
                                            contentDescription = stringResource(R.string.settings_search_clear_desc)
                                        )
                                    }
                                }
                            },
                            placeholder = {
                                Text(
                                    text = stringResource(R.string.voice_bookmarks_search_placeholder),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("voice_bookmarks_search_input"),
                            shape = RoundedCornerShape(14.dp)
                        )
                    }
                }

                if (filteredTriggers.isEmpty()) {
                    item(key = "vb_empty_state") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("voice_bookmarks_empty_card"),
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                            )
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PushPin,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(36.dp)
                                )
                                Text(
                                    text = stringResource(R.string.voice_bookmarks_empty_title),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = stringResource(R.string.voice_bookmarks_empty_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(
                                    onClick = {
                                        editingTrigger = null
                                        showAddOrEditDialog = true
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("voice_bookmarks_empty_add_button")
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.voice_bookmarks_add_button))
                                }
                            }
                        }
                    }
                } else {
                    items(
                        items = filteredTriggers,
                        key = { it.id }
                    ) { trigger ->
                        val boundOption = pinnedOptionByTurnKey["${trigger.targetConversationId}:${trigger.targetTurnId}"]
                        val dismissState = rememberSwipeToDismissBoxState(
                            confirmValueChange = { value ->
                                if (value == SwipeToDismissBoxValue.EndToStart) {
                                    triggerSwipeDelete(trigger)
                                    true
                                } else {
                                    false
                                }
                            }
                        )

                        SwipeToDismissBox(
                            state = dismissState,
                            enableDismissFromStartToEnd = false,
                            enableDismissFromEndToStart = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("voice_bookmark_swipe_${trigger.id}"),
                            backgroundContent = {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(MaterialTheme.colorScheme.errorContainer)
                                        .padding(horizontal = 20.dp),
                                    contentAlignment = Alignment.CenterEnd
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                        Text(
                                            text = "Delete",
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                }
                            }
                        ) {
                            CustomWakeTriggerCard(
                                trigger = trigger,
                                boundOption = boundOption,
                                onToggleEnabled = { enabled ->
                                    onToggleTriggerEnabled(trigger.id, enabled)
                                },
                                onEditOrRebind = {
                                    editingTrigger = trigger
                                    showAddOrEditDialog = true
                                },
                                onDelete = {
                                    triggerSwipeDelete(trigger)
                                },
                                onJump = {
                                    val convId = trigger.targetConversationId.toLongOrNull()
                                    val turnId = trigger.targetTurnId.toLongOrNull()
                                    if (convId != null && turnId != null && !trigger.isOrphaned) {
                                        onJumpToBookmark(convId, turnId)
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddOrEditDialog) {
        AddTriggerDialog(
            existingTrigger = editingTrigger,
            pinnedTurnOptions = pinnedTurnOptions,
            onValidatePhrase = onValidatePhrase,
            onSave = { rawPhrase, convId, turnId, label ->
                val result = onSaveTrigger(
                    editingTrigger?.id,
                    rawPhrase,
                    convId,
                    turnId,
                    label,
                    editingTrigger?.isEnabled ?: true
                )
                if (result is VoiceBookmarkSaveResult.Success) {
                    showAddOrEditDialog = false
                    editingTrigger = null
                }
                result
            },
            onDismiss = {
                showAddOrEditDialog = false
                editingTrigger = null
            },
            isVoiceToTextActive = isVoiceToTextActive,
            voiceToTextLiveTranscript = voiceToTextLiveTranscript,
            onStartVoiceCapture = onStartVoiceCapture,
            onStopVoiceCapture = onStopVoiceCapture,
            hasRecordAudioPermission = hasRecordAudioPermission,
            onRequestAudioPermission = onRequestAudioPermission,
            speechSilenceTimeoutMs = speechSilenceTimeoutMs
        )
    }
}

@Composable
private fun StatusMetricPill(
    label: String,
    containerColor: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = containerColor
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = contentColor,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomWakeTriggerCard(
    trigger: CustomWakeTriggerEntity,
    boundOption: PinnedTurnOption?,
    onToggleEnabled: (Boolean) -> Unit,
    onEditOrRebind: () -> Unit,
    onDelete: () -> Unit,
    onJump: () -> Unit
) {
    val cardBorder = if (trigger.isOrphaned) {
        BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.65f))
    } else if (trigger.isEnabled) {
        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("voice_bookmark_card_${trigger.id}"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (trigger.isOrphaned) {
                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.22f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            }
        ),
        border = cardBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (trigger.isEnabled && !trigger.isOrphaned) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.RecordVoiceOver,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = if (trigger.isEnabled && !trigger.isOrphaned) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        Text(
                            text = "\"${trigger.normalizedPhrase}\"",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = if (trigger.isEnabled && !trigger.isOrphaned) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Switch(
                    checked = trigger.isEnabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier
                        .testTag("voice_bookmark_toggle_${trigger.id}")
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                )
            }

            Text(
                text = trigger.label,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            if (boundOption != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "${boundOption.conversationTitle} • Turn #${boundOption.turnIndexInChat + 1} (${boundOption.sender})",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (boundOption.snippet.isNotBlank()) {
                            Text(
                                text = boundOption.snippet,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            } else {
                Text(
                    text = "Chat #${trigger.targetConversationId} • Turn #${trigger.targetTurnId}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (trigger.isOrphaned) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("voice_bookmark_orphaned_badge_${trigger.id}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.voice_bookmarks_orphaned_badge),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = stringResource(R.string.voice_bookmarks_orphaned_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (trigger.isOrphaned) {
                    FilledTonalButton(
                        onClick = onEditOrRebind,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("voice_bookmark_rebind_${trigger.id}")
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.voice_bookmarks_rebind_button))
                    }
                } else {
                    FilledTonalButton(
                        onClick = onJump,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("voice_bookmark_jump_${trigger.id}")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.voice_bookmarks_jump_button))
                    }
                }

                val editCd = stringResource(R.string.voice_bookmarks_edit_cd, trigger.label)
                IconButton(
                    onClick = onEditOrRebind,
                    modifier = Modifier
                        .testTag("voice_bookmark_edit_${trigger.id}")
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .semantics { contentDescription = editCd }
                ) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = editCd
                    )
                }

                val deleteCd = stringResource(R.string.voice_bookmarks_delete_cd, trigger.label)
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .testTag("voice_bookmark_delete_${trigger.id}")
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .semantics { contentDescription = deleteCd }
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = deleteCd,
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

/**
 * Dialog for adding or editing/rebinding a [CustomWakeTriggerEntity].
 * Includes inline voice capture protected by an active 2000ms silence timeout fallback so
 * noisy rooms cannot trap the user if no explicit `FINAL_PACKET` is delivered.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddTriggerDialog(
    existingTrigger: CustomWakeTriggerEntity?,
    pinnedTurnOptions: List<PinnedTurnOption>,
    onValidatePhrase: (rawPhrase: String, editingTriggerId: String?) -> TriggerPhraseValidationResult,
    onSave: suspend (
        rawPhrase: String,
        targetConversationId: String,
        targetTurnId: String,
        label: String
    ) -> VoiceBookmarkSaveResult,
    onDismiss: () -> Unit,
    isVoiceToTextActive: Boolean = false,
    voiceToTextLiveTranscript: String = "",
    onStartVoiceCapture: (onResult: (String) -> Unit) -> Boolean = { false },
    onStopVoiceCapture: (flushResult: Boolean) -> Unit = {},
    hasRecordAudioPermission: Boolean = true,
    onRequestAudioPermission: () -> Unit = {},
    speechSilenceTimeoutMs: Long = VoiceBookmarkUiDefaults.SPEECH_INPUT_SILENCE_TIMEOUT_MS
) {
    val coroutineScope = rememberCoroutineScope()

    var phraseInput by remember(existingTrigger?.id) {
        mutableStateOf(existingTrigger?.normalizedPhrase.orEmpty())
    }
    var selectedOption by remember(existingTrigger?.id, pinnedTurnOptions) {
        mutableStateOf(
            pinnedTurnOptions.firstOrNull {
                it.conversationId == existingTrigger?.targetConversationId &&
                    it.turnId == existingTrigger?.targetTurnId
            } ?: pinnedTurnOptions.firstOrNull()
        )
    }
    var labelInput by remember(existingTrigger?.id) {
        mutableStateOf(
            existingTrigger?.label
                ?: selectedOption?.defaultBookmarkLabel
                ?: ""
        )
    }
    var hasCustomEditedLabel by remember(existingTrigger?.id) {
        mutableStateOf(existingTrigger != null)
    }
    var targetDropdownExpanded by remember { mutableStateOf(false) }
    var serverSaveError by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    var isCapturingSpeech by remember { mutableStateOf(false) }
    var micCaptureTimedOutNotice by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            if (isCapturingSpeech || isVoiceToTextActive) {
                onStopVoiceCapture(false)
            }
        }
    }

    val stabilizedLiveTranscript = voiceToTextLiveTranscript.trim()

    // Mirror live speech transcript while capturing AND run an active 2000ms silence fallback timer
    // keyed on trimmed transcript so trailing breath/whitespace jitter cannot reset the countdown.
    LaunchedEffect(isCapturingSpeech, stabilizedLiveTranscript) {
        if (!isCapturingSpeech) return@LaunchedEffect
        if (stabilizedLiveTranscript.isNotBlank()) {
            phraseInput = stabilizedLiveTranscript
            serverSaveError = null
        }
        delay(speechSilenceTimeoutMs.coerceAtLeast(100L))
        if (isCapturingSpeech) {
            val stabilizedPartial = voiceToTextLiveTranscript.trim()
            if (stabilizedPartial.isNotBlank()) {
                phraseInput = stabilizedPartial
            }
            isCapturingSpeech = false
            micCaptureTimedOutNotice = true
            onStopVoiceCapture(true)
        }
    }

    // Hard safety cap so continuous ambient noise mutating partial tokens cannot trap the mic open
    LaunchedEffect(isCapturingSpeech) {
        if (!isCapturingSpeech) return@LaunchedEffect
        val maxWindowMs = (speechSilenceTimeoutMs.coerceAtLeast(100L) * 3L)
        delay(maxWindowMs)
        if (isCapturingSpeech) {
            val stabilizedPartial = voiceToTextLiveTranscript.trim()
            if (stabilizedPartial.isNotBlank()) {
                phraseInput = stabilizedPartial
            }
            isCapturingSpeech = false
            micCaptureTimedOutNotice = true
            onStopVoiceCapture(true)
        }
    }

    val validation = remember(phraseInput, existingTrigger?.id) {
        onValidatePhrase(phraseInput, existingTrigger?.id)
    }

    val dialogTitle = if (existingTrigger == null) {
        stringResource(R.string.add_trigger_dialog_title_add)
    } else {
        stringResource(R.string.add_trigger_dialog_title_edit)
    }

    AlertDialog(
        onDismissRequest = {
            if (isCapturingSpeech || isVoiceToTextActive) {
                isCapturingSpeech = false
                onStopVoiceCapture(false)
            }
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .testTag("add_trigger_dialog"),
        title = {
            Text(
                text = dialogTitle,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = phraseInput,
                    onValueChange = {
                        phraseInput = it
                        serverSaveError = null
                        micCaptureTimedOutNotice = false
                    },
                    label = { Text(stringResource(R.string.add_trigger_phrase_label)) },
                    placeholder = { Text(stringResource(R.string.add_trigger_phrase_placeholder)) },
                    singleLine = true,
                    isError = phraseInput.isNotBlank() && !validation.isValid,
                    trailingIcon = {
                        val micCd = if (isCapturingSpeech) {
                            stringResource(R.string.add_trigger_mic_stop_cd)
                        } else {
                            stringResource(R.string.add_trigger_mic_start_cd)
                        }
                        IconButton(
                            onClick = {
                                if (isCapturingSpeech) {
                                    isCapturingSpeech = false
                                    onStopVoiceCapture(true)
                                } else if (!hasRecordAudioPermission) {
                                    onRequestAudioPermission()
                                } else {
                                    micCaptureTimedOutNotice = false
                                    serverSaveError = null
                                    val started = onStartVoiceCapture { spokenResult ->
                                        val clean = spokenResult.trim()
                                        if (clean.isNotBlank()) {
                                            phraseInput = clean
                                        }
                                        isCapturingSpeech = false
                                    }
                                    isCapturingSpeech = started
                                }
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .semantics { contentDescription = micCd }
                                .testTag("add_trigger_mic_button")
                        ) {
                            Icon(
                                imageVector = if (isCapturingSpeech) Icons.Default.MicOff else Icons.Default.Mic,
                                contentDescription = micCd,
                                tint = if (isCapturingSpeech) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                }
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_trigger_phrase_input"),
                    shape = RoundedCornerShape(14.dp)
                )

                AnimatedVisibility(visible = isCapturingSpeech || micCaptureTimedOutNotice) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isCapturingSpeech) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("add_trigger_mic_status_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (isCapturingSpeech) Icons.Default.GraphicEq else Icons.Default.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = if (isCapturingSpeech) {
                                    stringResource(R.string.add_trigger_listening_hint)
                                } else {
                                    "Mic closed after 2.0s silence timeout."
                                },
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }

                if (validation.normalizedPhrase.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Normalized: \"${validation.normalizedPhrase}\"",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "${validation.syllableCount} syllables",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = if (validation.syllableCount >= 2) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            }
                        )
                    }
                }

                AnimatedVisibility(visible = (phraseInput.isNotBlank() && !validation.isValid) || serverSaveError != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("add_trigger_validation_error")
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = serverSaveError ?: validation.errorMessage.orEmpty(),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            val suggestion = validation.suggestion
                            if (serverSaveError == null && !suggestion.isNullOrBlank()) {
                                Text(
                                    text = suggestion,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }

                // Pinned conversation entry selector (ONLY individually pinned turns)
                if (pinnedTurnOptions.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("add_trigger_no_pinned_turns_notice")
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PushPin,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.add_trigger_no_pinned_turns),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        val selectedSummary = selectedOption?.let {
                            "${it.conversationTitle} • Turn #${it.turnIndexInChat + 1}"
                        }.orEmpty()
                        val pickerCd = stringResource(R.string.add_trigger_target_label)
                        OutlinedTextField(
                            value = selectedSummary,
                            onValueChange = {},
                            readOnly = true,
                            singleLine = true,
                            label = { Text(pickerCd) },
                            trailingIcon = {
                                Icon(
                                    imageVector = Icons.Default.ArrowDropDown,
                                    contentDescription = if (targetDropdownExpanded) "Collapse pinned entries" else "Expand pinned entries",
                                    modifier = Modifier.rotate(if (targetDropdownExpanded) 180f else 0f)
                                )
                            },
                            supportingText = selectedOption?.snippet?.takeIf { it.isNotBlank() }?.let { snippetText ->
                                {
                                    Text(
                                        text = snippetText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("add_trigger_target_picker"),
                            shape = RoundedCornerShape(14.dp)
                        )
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { contentDescription = pickerCd }
                                .clickable { targetDropdownExpanded = !targetDropdownExpanded }
                        )

                        DropdownMenu(
                            expanded = targetDropdownExpanded,
                            onDismissRequest = { targetDropdownExpanded = false }
                        ) {
                            pinnedTurnOptions.forEach { option ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(
                                                text = "${option.conversationTitle} • Turn #${option.turnIndexInChat + 1}",
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (option.snippet.isNotBlank()) {
                                                Text(
                                                    text = "${option.sender}: ${option.snippet}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    },
                                    onClick = {
                                        val previousDefault = selectedOption?.defaultBookmarkLabel
                                        selectedOption = option
                                        if (!hasCustomEditedLabel || labelInput.isBlank() || labelInput == previousDefault) {
                                            labelInput = option.defaultBookmarkLabel
                                        }
                                        targetDropdownExpanded = false
                                    },
                                    modifier = Modifier.testTag("add_trigger_turn_option_${option.turnId}")
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = labelInput,
                    onValueChange = {
                        labelInput = it
                        hasCustomEditedLabel = it.isNotBlank()
                    },
                    label = { Text(stringResource(R.string.add_trigger_label_field)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_trigger_label_input"),
                    shape = RoundedCornerShape(14.dp)
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val target = selectedOption ?: return@Button
                    isSaving = true
                    coroutineScope.launch {
                        when (val saveResult = onSave(
                            phraseInput,
                            target.conversationId,
                            target.turnId,
                            labelInput.ifBlank { target.defaultBookmarkLabel }
                        )) {
                            is VoiceBookmarkSaveResult.Success -> Unit
                            is VoiceBookmarkSaveResult.ValidationFailed -> {
                                serverSaveError = saveResult.validation.errorMessage
                            }
                            is VoiceBookmarkSaveResult.InvalidTarget -> {
                                serverSaveError = saveResult.message
                            }
                        }
                        isSaving = false
                    }
                },
                enabled = validation.isValid && selectedOption != null && !isSaving,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("add_trigger_save_button")
            ) {
                Text(stringResource(R.string.add_trigger_save_button))
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = {
                    if (isCapturingSpeech || isVoiceToTextActive) {
                        isCapturingSpeech = false
                        onStopVoiceCapture(false)
                    }
                    onDismiss()
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("add_trigger_cancel_button")
            ) {
                Text(stringResource(R.string.conflict_action_cancel))
            }
        }
    )
}
