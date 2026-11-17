package com.example.studio.clipboard

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.theme.ClipboardAmoledCanvas
import com.example.ui.theme.ClipboardDeepSlateCard
import com.example.ui.theme.ClipboardDeleteCrimson
import com.example.ui.theme.ClipboardDriveQueuedAmber
import com.example.ui.theme.ClipboardDriveSavedEmerald
import com.example.ui.theme.ClipboardObsidianWell
import com.example.ui.theme.ClipboardSelectedCyanBorder
import com.example.ui.theme.ClipboardSlateBorder
import com.example.ui.theme.ClipboardTextPrimary
import com.example.ui.theme.ClipboardTextSecondary
import com.example.ui.theme.ClipboardVioletAccent
import com.example.util.StudioStorageBreakdown
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Stateful Phase 2A Video Snippet Clipboard Panel integrated with [LocalDiskVideoSnippetClipboard]
 * and Android's zero-permission Photo Picker (`PickVisualMedia.VideoOnly`).
 *
 * Tuned for Samsung Galaxy Note 20 5G (`SM-N981U`, `412dp × 915dp`) in True-Black AMOLED &
 * Deep Slate (`#141B26`) Material 3 styling with `>= 48.dp` accessible touch targets.
 */
@Composable
fun VideoSnippetClipboardPanel(
    clipboard: LocalDiskVideoSnippetClipboard,
    projectId: String = LocalDiskVideoSnippetClipboard.DEFAULT_CLIPBOARD_PROJECT_ID,
    onStatusMessage: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val itemsFlow = remember(clipboard, projectId) {
        clipboard.observeClipboardItems(projectId)
    }
    val items by itemsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    var quotaRefreshTick by remember { mutableIntStateOf(0) }
    var statusFeedback by rememberSaveable { mutableStateOf<String?>(null) }
    var expandedTrimSnippetId by rememberSaveable { mutableStateOf<String?>(null) }

    val breakdown = remember(clipboard, items.size, items.sumOf { it.byteSize }, quotaRefreshTick) {
        clipboard.currentStorageBreakdown()
    }

    fun emitFeedback(msg: String) {
        statusFeedback = msg
        quotaRefreshTick++
        onStatusMessage?.invoke(msg)
    }

    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                when (val result = clipboard.stageVideoUri(uri = uri, projectId = projectId)) {
                    is StageClipResult.Staged -> {
                        val sizeText = formatClipboardBytes(result.byteSize)
                        val hwmSuffix = if (result.isHighWaterMarkReached) " • 80% HWM reached" else ""
                        emitFeedback("Staged ${result.snippet.sourceVideoId} ($sizeText)$hwmSuffix")
                    }
                    is StageClipResult.DuplicateClip -> {
                        emitFeedback(
                            "Duplicate clip skipped (SHA-256 matches ${result.existingSnippet.sourceVideoId})"
                        )
                    }
                    is StageClipResult.QuotaExceeded -> {
                        val reason = if (result.isPhysicalFloorBreached) {
                            "256 MB device storage floor reached"
                        } else {
                            "Studio storage quota full"
                        }
                        emitFeedback("Import rejected: $reason (${formatClipboardBytes(result.requestedBytes)})")
                    }
                    is StageClipResult.InvalidClip -> {
                        emitFeedback("Import error: ${result.reason}")
                    }
                }
            }
        }
    }

    LaunchedEffect(items) {
        if (expandedTrimSnippetId != null && items.none { it.snippet.snippetId == expandedTrimSnippetId }) {
            expandedTrimSnippetId = null
        }
    }

    VideoSnippetClipboardPanelContent(
        items = items,
        storageBreakdown = breakdown,
        statusMessage = statusFeedback,
        expandedTrimSnippetId = expandedTrimSnippetId,
        onImportClipClick = {
            videoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
            )
        },
        onQueueSelectedToDriveClick = {
            scope.launch {
                val count = clipboard.queueSelectedSnippetsForDriveBackup(projectId = projectId)
                if (count > 0) {
                    emitFeedback("Queued $count selected snippet(s) for Google Drive backup")
                } else {
                    emitFeedback("Select at least one snippet to queue for Google Drive")
                }
            }
        },
        onToggleSelected = { snippetId, checked ->
            scope.launch {
                clipboard.setSnippetSelected(snippetId, checked)
                quotaRefreshTick++
            }
        },
        onMoveUp = { snippetId ->
            scope.launch {
                if (clipboard.moveSnippetUp(snippetId)) {
                    emitFeedback("Moved snippet earlier in timeline order")
                }
            }
        },
        onMoveDown = { snippetId ->
            scope.launch {
                if (clipboard.moveSnippetDown(snippetId)) {
                    emitFeedback("Moved snippet later in timeline order")
                }
            }
        },
        onToggleTrimEditor = { snippetId ->
            expandedTrimSnippetId = if (expandedTrimSnippetId == snippetId) null else snippetId
        },
        onApplyTrim = { snippetId, newStartMs, newEndMs ->
            scope.launch {
                when (val res = clipboard.trimSnippet(snippetId, newStartMs, newEndMs)) {
                    is TrimClipResult.Updated -> {
                        expandedTrimSnippetId = null
                        emitFeedback(
                            "Trimmed ${res.snippet.sourceVideoId} to ${res.snippet.startMs} ms – ${res.snippet.endMs} ms"
                        )
                    }
                    is TrimClipResult.InvalidBounds -> {
                        emitFeedback(res.reason)
                    }
                    is TrimClipResult.NotFound -> {
                        emitFeedback("Snippet no longer exists")
                    }
                }
            }
        },
        onUndoSnippet = { snippetId ->
            scope.launch {
                val restored = clipboard.undoSnippetEdits(snippetId)
                if (restored != null) {
                    emitFeedback(
                        "Restored ${restored.sourceVideoId} (${restored.startMs} ms – ${restored.endMs} ms, #${restored.selectionOrderIndex + 1})"
                    )
                }
            }
        },
        onQueueSingleToDrive = { snippetId ->
            scope.launch {
                val queued = clipboard.queueSnippetForDriveBackup(snippetId)
                if (queued != null) {
                    emitFeedback("Queued snippet for Google Drive backup")
                } else {
                    emitFeedback("Unable to queue missing local clip file")
                }
            }
        },
        onDeleteSnippet = { snippetId ->
            scope.launch {
                if (clipboard.deleteSnippet(snippetId)) {
                    emitFeedback("Removed snippet from local clipboard")
                }
            }
        },
        modifier = modifier
    )
}

/**
 * Stateless presentation layer for the Video Snippet Clipboard UI, facilitating deterministic
 * Compose tests and clean separation of concerns.
 */
@Composable
fun VideoSnippetClipboardPanelContent(
    items: List<VideoClipboardItemUiModel>,
    storageBreakdown: StudioStorageBreakdown,
    statusMessage: String?,
    expandedTrimSnippetId: String?,
    onImportClipClick: () -> Unit,
    onQueueSelectedToDriveClick: () -> Unit,
    onToggleSelected: (String, Boolean) -> Unit,
    onMoveUp: (String) -> Unit,
    onMoveDown: (String) -> Unit,
    onToggleTrimEditor: (String) -> Unit,
    onApplyTrim: (String, Long, Long) -> Unit,
    onUndoSnippet: (String) -> Unit,
    onQueueSingleToDrive: (String) -> Unit,
    onDeleteSnippet: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val selectedCount = remember(items) { items.count { it.snippet.isSelected } }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ClipboardAmoledCanvas)
            .testTag("video_snippet_clipboard_panel"),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp)
                .background(ClipboardObsidianWell)
                .testTag("video_clipboard_list"),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "clipboard_quota_and_toolbar") {
                ClipboardHeaderAndQuotaCard(
                    storageBreakdown = storageBreakdown,
                    selectedCount = selectedCount,
                    statusMessage = statusMessage,
                    onImportClipClick = onImportClipClick,
                    onQueueSelectedToDriveClick = onQueueSelectedToDriveClick
                )
            }

            if (items.isEmpty()) {
                item(key = "clipboard_empty_state") {
                    ClipboardEmptyStateCard()
                }
            } else {
                itemsIndexed(
                    items = items,
                    key = { _, item -> item.snippet.snippetId }
                ) { index, item ->
                    val snippetId = item.snippet.snippetId
                    VideoSnippetClipboardRowCard(
                        item = item,
                        canMoveUp = index > 0,
                        canMoveDown = index < items.lastIndex,
                        isTrimEditorExpanded = expandedTrimSnippetId == snippetId,
                        onToggleSelected = { checked -> onToggleSelected(snippetId, checked) },
                        onMoveUp = { onMoveUp(snippetId) },
                        onMoveDown = { onMoveDown(snippetId) },
                        onToggleTrimEditor = { onToggleTrimEditor(snippetId) },
                        onApplyTrim = { startMs, endMs -> onApplyTrim(snippetId, startMs, endMs) },
                        onUndo = { onUndoSnippet(snippetId) },
                        onQueueDrive = { onQueueSingleToDrive(snippetId) },
                        onDelete = { onDeleteSnippet(snippetId) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ClipboardHeaderAndQuotaCard(
    storageBreakdown: StudioStorageBreakdown,
    selectedCount: Int,
    statusMessage: String?,
    onImportClipClick: () -> Unit,
    onQueueSelectedToDriveClick: () -> Unit
) {
    val usagePercent = remember(storageBreakdown.usageRatio) {
        (storageBreakdown.usageRatio * 100f).roundToLong().toInt().coerceIn(0, 100)
    }
    val progressColor = when {
        storageBreakdown.isQuotaExceeded -> ClipboardDeleteCrimson
        storageBreakdown.isHighWaterMarkReached -> ClipboardDriveQueuedAmber
        else -> ClipboardSelectedCyanBorder
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("video_clipboard_quota_card"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = ClipboardDeepSlateCard),
        border = BorderStroke(1.dp, ClipboardSlateBorder)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.VideoFile,
                        contentDescription = null,
                        tint = ClipboardSelectedCyanBorder,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.video_clipboard_title),
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = ClipboardTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.video_clipboard_subtitle),
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = ClipboardTextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (storageBreakdown.isHighWaterMarkReached) {
                    Surface(
                        modifier = Modifier.testTag("video_clipboard_hwm_badge"),
                        shape = RoundedCornerShape(8.dp),
                        color = progressColor.copy(alpha = 0.18f),
                        border = BorderStroke(1.dp, progressColor.copy(alpha = 0.65f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = null,
                                tint = progressColor,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = stringResource(R.string.video_clipboard_hwm_warning),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = progressColor
                            )
                        }
                    }
                }
            }

            LinearProgressIndicator(
                progress = { storageBreakdown.usageRatio },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(4.dp)),
                color = progressColor,
                trackColor = ClipboardObsidianWell
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(
                        R.string.video_clipboard_quota_format,
                        formatClipboardBytes(storageBreakdown.videoClipboardBytes),
                        storageBreakdown.usedMbFormatted,
                        storageBreakdown.limitMb,
                        usagePercent
                    ),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = ClipboardTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("video_clipboard_quota_text")
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(
                        R.string.settings_studio_storage_free_partition,
                        storageBreakdown.availableGbFormatted
                    ),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = ClipboardTextPrimary
                )
            }

            if (!statusMessage.isNullOrBlank()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("video_clipboard_status_banner"),
                    shape = RoundedCornerShape(8.dp),
                    color = ClipboardObsidianWell,
                    border = BorderStroke(1.dp, ClipboardSelectedCyanBorder.copy(alpha = 0.4f))
                ) {
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = ClipboardSelectedCyanBorder,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onImportClipClick,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("video_clipboard_import_button"),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ClipboardSelectedCyanBorder,
                        contentColor = ClipboardAmoledCanvas
                    )
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.video_clipboard_import_button),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                OutlinedButton(
                    onClick = onQueueSelectedToDriveClick,
                    enabled = selectedCount > 0,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("video_clipboard_queue_selected_button"),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(
                        1.dp,
                        if (selectedCount > 0) ClipboardVioletAccent else ClipboardSlateBorder
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = ClipboardTextPrimary,
                        disabledContentColor = ClipboardTextSecondary.copy(alpha = 0.5f)
                    )
                ) {
                    Icon(
                        imageVector = Icons.Filled.CloudUpload,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.video_clipboard_queue_selected_button, selectedCount),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun ClipboardEmptyStateCard() {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("video_clipboard_empty_state"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = ClipboardDeepSlateCard),
        border = BorderStroke(1.dp, ClipboardSlateBorder)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.VideoFile,
                contentDescription = null,
                tint = ClipboardVioletAccent,
                modifier = Modifier.size(34.dp)
            )
            Text(
                text = stringResource(R.string.video_clipboard_empty_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = ClipboardTextPrimary
            )
            Text(
                text = stringResource(R.string.video_clipboard_empty_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = ClipboardTextSecondary
            )
        }
    }
}

@Composable
private fun VideoSnippetClipboardRowCard(
    item: VideoClipboardItemUiModel,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    isTrimEditorExpanded: Boolean,
    onToggleSelected: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onToggleTrimEditor: () -> Unit,
    onApplyTrim: (Long, Long) -> Unit,
    onUndo: () -> Unit,
    onQueueDrive: () -> Unit,
    onDelete: () -> Unit
) {
    val snippet = item.snippet
    val id = snippet.snippetId
    val cardBorderColor = if (snippet.isSelected) {
        ClipboardSelectedCyanBorder
    } else {
        ClipboardSlateBorder
    }

    val selectContentDesc = stringResource(R.string.video_clipboard_select_desc, item.fileName)
    val moveUpDesc = stringResource(R.string.video_clipboard_move_up_desc, item.fileName)
    val moveDownDesc = stringResource(R.string.video_clipboard_move_down_desc, item.fileName)
    val trimDesc = stringResource(R.string.video_clipboard_trim_desc, item.fileName)
    val undoDesc = stringResource(R.string.video_clipboard_undo_desc, item.fileName)
    val driveQueueDesc = stringResource(R.string.video_clipboard_drive_queue_desc, item.fileName)
    val deleteDesc = stringResource(R.string.video_clipboard_delete_desc, item.fileName)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("video_snippet_row_$id"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = ClipboardDeepSlateCard),
        border = BorderStroke(if (snippet.isSelected) 1.5.dp else 1.dp, cardBorderColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Top Row: Selection Checkbox + Order Badge + Filename + Drive Status Badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Checkbox(
                        checked = snippet.isSelected,
                        onCheckedChange = onToggleSelected,
                        colors = CheckboxDefaults.colors(
                            checkedColor = ClipboardSelectedCyanBorder,
                            uncheckedColor = ClipboardTextSecondary,
                            checkmarkColor = ClipboardAmoledCanvas
                        ),
                        modifier = Modifier
                            .semantics { contentDescription = selectContentDesc }
                            .testTag("video_snippet_checkbox_$id")
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = ClipboardVioletAccent.copy(alpha = 0.2f),
                            border = BorderStroke(1.dp, ClipboardVioletAccent.copy(alpha = 0.55f))
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.video_clipboard_order_badge,
                                    snippet.selectionOrderIndex + 1
                                ),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp
                                ),
                                color = ClipboardTextPrimary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }

                        Text(
                            text = item.fileName,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = ClipboardTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("video_snippet_filename_$id")
                        )
                    }

                    SnippetDriveStatusBadge(
                        status = item.driveStatus,
                        modifier = Modifier.testTag("video_snippet_drive_badge_$id")
                    )
                }
            }

            // Metadata Strip: Trimmed Time Range (startMs - endMs), Duration, Byte Size
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = ClipboardObsidianWell,
                border = BorderStroke(1.dp, ClipboardSlateBorder.copy(alpha = 0.8f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(
                                R.string.video_clipboard_range_format,
                                snippet.startMs,
                                snippet.endMs
                            ),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = ClipboardSelectedCyanBorder,
                            modifier = Modifier.testTag("video_snippet_range_$id")
                        )

                        Text(
                            text = formatClipboardBytes(item.byteSize),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Medium
                            ),
                            color = ClipboardTextPrimary,
                            modifier = Modifier.testTag("video_snippet_size_$id")
                        )
                    }

                    Text(
                        text = stringResource(
                            R.string.video_clipboard_duration_format,
                            formatDurationSeconds(snippet.durationMs),
                            snippet.durationMs
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = ClipboardTextSecondary,
                        modifier = Modifier.testTag("video_snippet_duration_$id")
                    )
                }
            }

            // Primary Edit Buttons: Trim Range Editor + Non-Destructive Undo (>= 48.dp touch targets)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onToggleTrimEditor,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .semantics { contentDescription = trimDesc }
                        .testTag("video_snippet_trim_toggle_$id"),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(
                        1.dp,
                        if (isTrimEditorExpanded) ClipboardSelectedCyanBorder else ClipboardSlateBorder
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = if (isTrimEditorExpanded) {
                            ClipboardSelectedCyanBorder
                        } else {
                            ClipboardTextPrimary
                        }
                    )
                ) {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.video_clipboard_trim_button),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1
                    )
                }

                OutlinedButton(
                    onClick = onUndo,
                    enabled = item.hasOriginalSnapshot,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .semantics { contentDescription = undoDesc }
                        .testTag("video_snippet_undo_$id"),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(
                        1.dp,
                        if (item.hasOriginalSnapshot) ClipboardVioletAccent else ClipboardSlateBorder
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = ClipboardTextPrimary,
                        disabledContentColor = ClipboardTextSecondary.copy(alpha = 0.45f)
                    )
                ) {
                    Icon(
                        imageVector = Icons.Filled.Restore,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.video_clipboard_undo_button),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1
                    )
                }
            }

            // Order & Utility Icon Strip: Move Up, Move Down, Drive Queue, Delete (each >= 48.dp x 48.dp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onMoveUp,
                        enabled = canMoveUp,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("video_snippet_move_up_$id")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ArrowUpward,
                            contentDescription = moveUpDesc,
                            tint = if (canMoveUp) {
                                ClipboardTextPrimary
                            } else {
                                ClipboardTextSecondary.copy(alpha = 0.35f)
                            },
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    IconButton(
                        onClick = onMoveDown,
                        enabled = canMoveDown,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("video_snippet_move_down_$id")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ArrowDownward,
                            contentDescription = moveDownDesc,
                            tint = if (canMoveDown) {
                                ClipboardTextPrimary
                            } else {
                                ClipboardTextSecondary.copy(alpha = 0.35f)
                            },
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onQueueDrive,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("video_snippet_drive_queue_$id")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CloudUpload,
                            contentDescription = driveQueueDesc,
                            tint = when (item.driveStatus) {
                                SnippetDriveBackupStatus.SAVED_TO_DRIVE -> ClipboardDriveSavedEmerald
                                SnippetDriveBackupStatus.QUEUED_FOR_DRIVE -> ClipboardDriveQueuedAmber
                                SnippetDriveBackupStatus.LOCAL_CACHE -> ClipboardSelectedCyanBorder
                            },
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("video_snippet_delete_$id")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = deleteDesc,
                            tint = ClipboardDeleteCrimson,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Expandable Non-Destructive Trim Editor (RangeSlider + Start/End ms inputs)
            AnimatedVisibility(visible = isTrimEditorExpanded) {
                SnippetInlineTrimRangeEditor(
                    snippetId = id,
                    currentStartMs = snippet.startMs,
                    currentEndMs = snippet.endMs,
                    sourceMaxDurationMs = item.sourceMaxDurationMs,
                    onApplyTrim = onApplyTrim,
                    onCancel = onToggleTrimEditor
                )
            }
        }
    }
}

@Composable
private fun SnippetDriveStatusBadge(
    status: SnippetDriveBackupStatus,
    modifier: Modifier = Modifier
) {
    val (accentColor, icon, labelRes) = when (status) {
        SnippetDriveBackupStatus.SAVED_TO_DRIVE -> Triple(
            ClipboardDriveSavedEmerald,
            Icons.Filled.CloudDone,
            R.string.video_clipboard_badge_saved_drive
        )
        SnippetDriveBackupStatus.QUEUED_FOR_DRIVE -> Triple(
            ClipboardDriveQueuedAmber,
            Icons.Filled.CloudSync,
            R.string.video_clipboard_badge_queued_drive
        )
        SnippetDriveBackupStatus.LOCAL_CACHE -> Triple(
            ClipboardTextSecondary,
            Icons.Filled.Storage,
            R.string.video_clipboard_badge_local_only
        )
    }

    Surface(
        modifier = modifier.semantics(mergeDescendants = true) {},
        shape = RoundedCornerShape(6.dp),
        color = accentColor.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.5f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = stringResource(labelRes),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = accentColor,
                maxLines = 1
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SnippetInlineTrimRangeEditor(
    snippetId: String,
    currentStartMs: Long,
    currentEndMs: Long,
    sourceMaxDurationMs: Long,
    onApplyTrim: (Long, Long) -> Unit,
    onCancel: () -> Unit
) {
    var startInputText by remember(snippetId, currentStartMs) {
        mutableStateOf(currentStartMs.toString())
    }
    var endInputText by remember(snippetId, currentEndMs) {
        mutableStateOf(currentEndMs.toString())
    }

    val parsedStart = startInputText.trim().toLongOrNull()
    val parsedEnd = endInputText.trim().toLongOrNull()
    val isRangeValid = parsedStart != null &&
        parsedEnd != null &&
        LocalDiskVideoSnippetClipboard.isValidTrimRange(parsedStart, parsedEnd)

    val effectiveMaxMs = maxOf(
        sourceMaxDurationMs,
        currentEndMs,
        parsedEnd ?: 0L,
        1_000L
    )
    val sliderStart = (parsedStart ?: currentStartMs).coerceIn(0L, effectiveMaxMs - 1L).toFloat()
    val sliderEnd = (parsedEnd ?: currentEndMs).coerceIn(sliderStart.roundToLong() + 1L, effectiveMaxMs).toFloat()

    val textFieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = ClipboardTextPrimary,
        unfocusedTextColor = ClipboardTextPrimary,
        focusedBorderColor = ClipboardSelectedCyanBorder,
        unfocusedBorderColor = ClipboardSlateBorder,
        focusedLabelColor = ClipboardSelectedCyanBorder,
        unfocusedLabelColor = ClipboardTextSecondary,
        cursorColor = ClipboardSelectedCyanBorder
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .background(ClipboardObsidianWell, RoundedCornerShape(10.dp))
            .padding(12.dp)
            .testTag("video_snippet_trim_editor_$snippetId"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        HorizontalDivider(color = ClipboardSlateBorder.copy(alpha = 0.6f))

        Text(
            text = stringResource(R.string.video_clipboard_trim_editor_title),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = ClipboardTextPrimary
        )

        RangeSlider(
            value = sliderStart..sliderEnd,
            onValueChange = { updatedRange ->
                val rawStart = updatedRange.start.roundToLong().coerceAtLeast(0L)
                val rawEnd = updatedRange.endInclusive.roundToLong().coerceAtLeast(rawStart + 1L)
                startInputText = rawStart.toString()
                endInputText = rawEnd.toString()
            },
            valueRange = 0f..effectiveMaxMs.toFloat(),
            colors = SliderDefaults.colors(
                thumbColor = ClipboardSelectedCyanBorder,
                activeTrackColor = ClipboardSelectedCyanBorder,
                inactiveTrackColor = ClipboardSlateBorder
            ),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("video_snippet_trim_slider_$snippetId")
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = startInputText,
                onValueChange = { next ->
                    startInputText = next.filter { it.isDigit() || it == '-' }
                },
                label = {
                    Text(
                        text = stringResource(R.string.video_clipboard_trim_start_label),
                        style = MaterialTheme.typography.labelSmall
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = textFieldColors,
                modifier = Modifier
                    .weight(1f)
                    .testTag("video_snippet_trim_start_input_$snippetId")
            )

            OutlinedTextField(
                value = endInputText,
                onValueChange = { next ->
                    endInputText = next.filter { it.isDigit() || it == '-' }
                },
                label = {
                    Text(
                        text = stringResource(R.string.video_clipboard_trim_end_label),
                        style = MaterialTheme.typography.labelSmall
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = textFieldColors,
                modifier = Modifier
                    .weight(1f)
                    .testTag("video_snippet_trim_end_input_$snippetId")
            )
        }

        val validPreviewSpan = if (parsedStart != null && parsedEnd != null && isRangeValid) {
            Triple(parsedStart, parsedEnd, parsedEnd - parsedStart)
        } else {
            null
        }
        Text(
            text = if (validPreviewSpan != null) {
                stringResource(
                    R.string.video_clipboard_trim_valid_preview,
                    validPreviewSpan.first,
                    validPreviewSpan.second,
                    validPreviewSpan.third
                )
            } else {
                stringResource(R.string.video_clipboard_trim_invalid_error)
            },
            style = MaterialTheme.typography.labelSmall,
            color = if (validPreviewSpan != null) ClipboardDriveSavedEmerald else ClipboardDeleteCrimson,
            modifier = Modifier.testTag("video_snippet_trim_validation_$snippetId")
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("video_snippet_trim_cancel_$snippetId"),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, ClipboardSlateBorder),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = ClipboardTextSecondary)
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.video_clipboard_trim_cancel_button),
                    style = MaterialTheme.typography.labelMedium
                )
            }

            Button(
                onClick = {
                    if (parsedStart != null && parsedEnd != null && isRangeValid) {
                        onApplyTrim(parsedStart, parsedEnd)
                    }
                },
                enabled = isRangeValid,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("video_snippet_trim_apply_$snippetId"),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ClipboardSelectedCyanBorder,
                    contentColor = ClipboardAmoledCanvas,
                    disabledContainerColor = ClipboardSlateBorder.copy(alpha = 0.5f),
                    disabledContentColor = ClipboardTextSecondary.copy(alpha = 0.5f)
                )
            ) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.video_clipboard_trim_apply_button),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
        }
    }
}

internal fun formatClipboardBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe >= 1024L * 1024L -> String.format(
            Locale.US,
            "%.2f MB",
            safe.toDouble() / (1024.0 * 1024.0)
        )
        safe >= 1024L -> String.format(
            Locale.US,
            "%.1f KB",
            safe.toDouble() / 1024.0
        )
        else -> "$safe B"
    }
}

internal fun formatDurationSeconds(durationMs: Long): String {
    val safeMs = durationMs.coerceAtLeast(0L)
    return String.format(Locale.US, "%.2fs", safeMs.toDouble() / 1000.0)
}
