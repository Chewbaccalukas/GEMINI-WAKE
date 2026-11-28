package com.example.nexus.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.nexus.engine.BatchRenameConvention
import com.example.nexus.engine.BatchRenamePreviewItem
import com.example.nexus.engine.ChatExportFormat
import com.example.nexus.engine.ChatSessionTranscriptExporter
import com.example.nexus.engine.IntelligentExportFileNamer
import com.example.nexus.engine.PdfFontStyle
import com.example.nexus.engine.RecentExportsBatchRenamer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Material 3 adaptive dialog launched from the Nexus Workspace header bar or Files tab
 * allowing users to toggle between Formatted PDF and Plain Text (.txt) via radio buttons,
 * inspect the derived topic & timestamp-prefixed filename, review a scrollable text/metadata
 * preview or launch the rendered `PdfRenderer` PDF Preview Modal, monitor PDF generation
 * progress, and select multiple Recent Exports to package into a single bulk `.zip` file.
 */
@Composable
fun NexusChatExportDialog(
    chat: ChatSession?,
    messages: List<ChatMessage>,
    isUsingFallbackChat: Boolean,
    selectedFormat: ChatExportFormat,
    isExporting: Boolean,
    onSelectFormat: (ChatExportFormat) -> Unit,
    onSaveToDevice: (Long) -> Unit,
    onShareFile: (Long) -> Unit,
    onDismiss: () -> Unit,
    exportProgressFraction: Float? = null,
    exportStatusLabel: String? = null,
    onPreviewPdf: (Long) -> Unit = {},
    recentExports: List<ChatSessionTranscriptExporter.RecentChatExportEntry> = emptyList(),
    selectedRecentExportIds: Set<String> = emptySet(),
    onToggleRecentSelection: (String) -> Unit = {},
    onToggleSelectAllRecent: () -> Unit = {},
    onBulkZipSave: () -> Unit = {},
    onBulkZipShare: () -> Unit = {},
    onRedownloadRecentExport: (ChatSessionTranscriptExporter.RecentChatExportEntry) -> Unit = {},
    onShareRecentExport: (ChatSessionTranscriptExporter.RecentChatExportEntry) -> Unit = {},
    onOpenRecentExport: (ChatSessionTranscriptExporter.RecentChatExportEntry) -> Unit = {},
    selectedPdfFontStyle: PdfFontStyle = PdfFontStyle.SANS_SERIF,
    onSelectPdfFontStyle: (PdfFontStyle) -> Unit = {},
    autoUploadToDriveEnabled: Boolean = false,
    isDriveAuthorized: Boolean = false,
    isDriveAutoUploading: Boolean = false,
    lastDriveBackupStatus: String? = null,
    onToggleAutoUploadToDrive: (Boolean) -> Unit = {},
    onRequestDriveAuthorization: () -> Unit = {},
    exportSuccessEvent: ChatExportSuccessEvent? = null,
    onDismissExportSuccess: () -> Unit = {},
    exportAuthorName: String = "Gemi User",
    onBatchRenameRecentExports: (List<BatchRenamePreviewItem>) -> Unit = {}
) {
    val exportTimestampMs = remember(chat?.id, messages.size) {
        System.currentTimeMillis()
    }
    val previewModel = remember(chat, messages, exportTimestampMs) {
        ChatSessionTranscriptExporter.buildPreviewModel(
            chat = chat,
            messages = messages,
            exportedAtMs = exportTimestampMs
        )
    }
    val hasExportableContent = previewModel.turns.isNotEmpty()
    val namingResult = remember(chat?.title, messages, selectedFormat, exportTimestampMs) {
        IntelligentExportFileNamer.buildChatExportNamingResult(
            chatTitle = chat?.title,
            messages = messages,
            format = selectedFormat,
            timestampMs = exportTimestampMs
        )
    }
    val previewFileName = namingResult.fileName
    val visibleRecentExports = remember(recentExports) {
        recentExports.take(ChatSessionTranscriptExporter.MAX_RECENT_EXPORTS)
    }
    var showBatchRenameDialog by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = { if (!isExporting) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .widthIn(max = 540.dp)
                .testTag("nexus_chat_export_dialog"),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp,
            shadowElevation = 12.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Icon(
                                imageVector = Icons.Default.FileDownload,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier
                                    .padding(8.dp)
                                    .size(20.dp)
                            )
                        }
                        Text(
                            text = stringResource(R.string.nexus_chat_export_dialog_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        enabled = !isExporting,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("nexus_chat_export_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.nexus_chat_export_dialog_close_cd)
                        )
                    }
                }

                // Subtle Animated Export Complete Banner
                ExportCompleteSuccessBanner(
                    event = exportSuccessEvent,
                    onDismiss = onDismissExportSuccess
                )

                // Active Chat Session Summary Card + Topic & Filename Preview
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("nexus_chat_export_summary_card"),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = previewModel.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.nexus_chat_export_message_count,
                                    previewModel.messageCount
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (previewModel.messageCount >= 20) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.tertiaryContainer
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.nexus_chat_export_large_history_badge,
                                            previewModel.messageCount
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            } else if (isUsingFallbackChat) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer
                                ) {
                                    Text(
                                        text = stringResource(R.string.nexus_chat_export_fallback_hint),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = stringResource(
                                R.string.nexus_chat_export_topic_preview,
                                namingResult.topicSummary
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("nexus_chat_export_topic_summary")
                        )
                        Text(
                            text = stringResource(R.string.nexus_chat_export_file_preview, previewFileName),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("nexus_chat_export_filename_preview")
                        )
                    }
                }

                // Radio-Button Format Selection ('Formatted PDF' vs 'Plain Text (.txt)')
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup()
                        .testTag("nexus_chat_export_format_toggle"),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.nexus_chat_export_format_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    val formatOptions = listOf(
                        Triple(
                            ChatExportFormat.PDF,
                            R.string.nexus_chat_export_format_pdf,
                            R.string.nexus_chat_export_format_pdf_desc
                        ) to "nexus_chat_export_format_pdf",
                        Triple(
                            ChatExportFormat.PLAIN_TEXT,
                            R.string.nexus_chat_export_format_txt,
                            R.string.nexus_chat_export_format_txt_desc
                        ) to "nexus_chat_export_format_txt"
                    )
                    formatOptions.forEach { (triple, tag) ->
                        val (format, titleRes, descRes) = triple
                        val isSelected = selectedFormat == format
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(12.dp))
                                .selectable(
                                    selected = isSelected,
                                    enabled = !isExporting,
                                    role = Role.RadioButton,
                                    onClick = { onSelectFormat(format) }
                                )
                                .testTag(tag),
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                }
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = null,
                                    enabled = !isExporting
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(titleRes),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = stringResource(descRes),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                // Export Settings (PDF Font Style + Embedded Metadata + Google Drive Auto-Upload)
                ExportSettingsSection(
                    selectedFormat = selectedFormat,
                    selectedPdfFontStyle = selectedPdfFontStyle,
                    enabled = !isExporting,
                    exportAuthorName = exportAuthorName,
                    autoUploadToDriveEnabled = autoUploadToDriveEnabled,
                    isDriveAuthorized = isDriveAuthorized,
                    isDriveAutoUploading = isDriveAutoUploading,
                    lastDriveBackupStatus = lastDriveBackupStatus,
                    onSelectPdfFontStyle = onSelectPdfFontStyle,
                    onToggleAutoUploadToDrive = onToggleAutoUploadToDrive,
                    onRequestDriveAuthorization = onRequestDriveAuthorization
                )

                // Scrollable Chat Content & Metadata Preview Window
                if (!hasExportableContent) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("nexus_chat_export_empty_notice"),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                        )
                    ) {
                        Text(
                            text = stringResource(R.string.nexus_chat_export_empty_notice),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                } else {
                    ChatExportScrollablePreviewCard(
                        previewModel = previewModel,
                        selectedFormat = selectedFormat,
                        selectedPdfFontStyle = selectedPdfFontStyle
                    )
                }

                // Export Generation Progress Bar & Status Indicator
                if (isExporting) {
                    val safeFraction = exportProgressFraction?.coerceIn(0f, 1f)
                    val resolvedLabel = exportStatusLabel?.takeIf { it.isNotBlank() } ?: if (selectedFormat == ChatExportFormat.PDF) {
                        stringResource(R.string.nexus_pdf_generating_status)
                    } else {
                        stringResource(R.string.nexus_txt_generating_status)
                    }
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("nexus_chat_export_progress_indicator"),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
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
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = resolvedLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (safeFraction != null) {
                                    Text(
                                        text = "${(safeFraction * 100f).roundToInt()}%",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.testTag("nexus_chat_export_progress_percent")
                                    )
                                }
                            }
                            if (safeFraction != null) {
                                LinearProgressIndicator(
                                    progress = { safeFraction },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .testTag("nexus_chat_export_progress_bar")
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .testTag("nexus_chat_export_progress_bar")
                                )
                            }
                        }
                    }
                }

                // Preview PDF Modal Button (review actual rendered A4 pages before Save/Share)
                if (selectedFormat == ChatExportFormat.PDF) {
                    FilledTonalButton(
                        onClick = { onPreviewPdf(exportTimestampMs) },
                        enabled = hasExportableContent && !isExporting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("nexus_chat_export_preview_pdf_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.nexus_chat_export_preview_pdf_button),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Delivery Actions (Share generated PDF/Text via Android Share Sheet or Save via SAF)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { onShareFile(exportTimestampMs) },
                        enabled = hasExportableContent && !isExporting,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("nexus_chat_export_share_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (selectedFormat == ChatExportFormat.PDF) {
                                stringResource(R.string.nexus_chat_export_share_pdf_button)
                            } else {
                                stringResource(R.string.nexus_chat_export_share_txt_button)
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Button(
                        onClick = { onSaveToDevice(exportTimestampMs) },
                        enabled = hasExportableContent && !isExporting,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("nexus_chat_export_save_button")
                    ) {
                        if (isExporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Save,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.nexus_chat_export_save_button),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Recent Exports List (last 5 generated files + Multi-Select Bulk ZIP Export & Batch Rename)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                RecentExportsSection(
                    recentExports = visibleRecentExports,
                    selectedIds = selectedRecentExportIds,
                    enabled = !isExporting,
                    onToggleSelection = onToggleRecentSelection,
                    onToggleSelectAll = onToggleSelectAllRecent,
                    onBulkZipSave = onBulkZipSave,
                    onBulkZipShare = onBulkZipShare,
                    onOpenBatchRename = { showBatchRenameDialog = true },
                    onOpenRecentExport = onOpenRecentExport,
                    onRedownloadRecentExport = onRedownloadRecentExport,
                    onShareRecentExport = onShareRecentExport
                )
            }
        }
    }

    if (showBatchRenameDialog) {
        val selectedEntries = remember(visibleRecentExports, selectedRecentExportIds) {
            visibleRecentExports.filter { it.id in selectedRecentExportIds }
        }
        if (selectedEntries.isNotEmpty()) {
            BatchRenameDialog(
                selectedEntries = selectedEntries,
                allRecentEntries = visibleRecentExports,
                onConfirmApply = { previews ->
                    showBatchRenameDialog = false
                    onBatchRenameRecentExports(previews)
                },
                onDismiss = { showBatchRenameDialog = false }
            )
        }
    }
}

@Composable
private fun ExportCompleteSuccessBanner(
    event: ChatExportSuccessEvent?,
    onDismiss: () -> Unit
) {
    AnimatedVisibility(
        visible = event != null,
        enter = fadeIn(animationSpec = tween(220)) + expandVertically(animationSpec = tween(240)),
        exit = fadeOut(animationSpec = tween(180)) + shrinkVertically(animationSpec = tween(200))
    ) {
        if (event != null) {
            val iconScale = remember(event.id) { Animatable(0.65f) }
            LaunchedEffect(event.id) {
                iconScale.snapTo(0.65f)
                iconScale.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                )
            }
            val sizeLabel = remember(event.byteSize) {
                ChatSessionTranscriptExporter.formatByteSizeLabel(event.byteSize)
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("nexus_chat_export_success_banner"),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.78f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = stringResource(R.string.nexus_export_complete_title),
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier
                            .size(24.dp)
                            .scale(iconScale.value)
                            .testTag("nexus_chat_export_success_icon")
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.nexus_export_complete_title),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Text(
                            text = "${event.fileName} • $sizeLabel • ${event.destinationLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        val driveNote = event.driveStatusNote
                        if (!driveNote.isNullOrBlank()) {
                            Text(
                                text = driveNote,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("nexus_chat_export_success_dismiss_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.nexus_export_complete_dismiss_cd),
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExportSettingsSection(
    selectedFormat: ChatExportFormat,
    selectedPdfFontStyle: PdfFontStyle,
    enabled: Boolean,
    exportAuthorName: String,
    autoUploadToDriveEnabled: Boolean,
    isDriveAuthorized: Boolean,
    isDriveAutoUploading: Boolean,
    lastDriveBackupStatus: String?,
    onSelectPdfFontStyle: (PdfFontStyle) -> Unit,
    onToggleAutoUploadToDrive: (Boolean) -> Unit,
    onRequestDriveAuthorization: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("nexus_export_settings_section"),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Tune,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(R.string.nexus_export_settings_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }

            // PDF Font Style Selector + Metadata Injection Notice
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.nexus_export_font_style_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup()
                        .testTag("nexus_export_font_style_group"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val fontOptions = listOf(
                        Triple(
                            PdfFontStyle.SANS_SERIF,
                            R.string.nexus_export_font_style_sans,
                            "nexus_export_font_style_sans_serif"
                        ),
                        Triple(
                            PdfFontStyle.SERIF,
                            R.string.nexus_export_font_style_serif,
                            "nexus_export_font_style_serif"
                        ),
                        Triple(
                            PdfFontStyle.MONOSPACE,
                            R.string.nexus_export_font_style_mono,
                            "nexus_export_font_style_mono"
                        )
                    )
                    fontOptions.forEach { (style, labelRes, tag) ->
                        val isSelected = selectedPdfFontStyle == style
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(10.dp))
                                .selectable(
                                    selected = isSelected,
                                    enabled = enabled,
                                    role = Role.RadioButton,
                                    onClick = { onSelectPdfFontStyle(style) }
                                )
                                .testTag(tag),
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                }
                            )
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = stringResource(labelRes),
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontFamily = style.composeFontFamily,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                    ),
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                if (selectedFormat == ChatExportFormat.PDF) {
                    Text(
                        text = stringResource(R.string.nexus_export_metadata_summary, exportAuthorName),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("nexus_export_metadata_summary")
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            // Google Drive Auto-Upload to Dedicated 'Gemi' Folder
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("nexus_export_auto_upload_drive_row"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = if (isDriveAuthorized) Icons.Default.CloudDone else Icons.Default.CloudUpload,
                        contentDescription = null,
                        tint = if (autoUploadToDriveEnabled) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(20.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.nexus_export_auto_drive_title),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(R.string.nexus_export_auto_drive_desc),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Switch(
                        checked = autoUploadToDriveEnabled,
                        onCheckedChange = onToggleAutoUploadToDrive,
                        enabled = enabled,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("nexus_export_auto_upload_drive_switch")
                    )
                }

                if (autoUploadToDriveEnabled) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        if (isDriveAuthorized) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.testTag("nexus_export_drive_ready_badge")
                            ) {
                                Text(
                                    text = stringResource(R.string.nexus_export_auto_drive_connected),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        } else {
                            OutlinedButton(
                                onClick = onRequestDriveAuthorization,
                                enabled = enabled,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("nexus_export_connect_drive_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CloudUpload,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.nexus_export_auto_drive_connect),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    if (isDriveAutoUploading) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .testTag("nexus_export_drive_uploading_bar")
                        )
                    }

                    if (!lastDriveBackupStatus.isNullOrBlank()) {
                        Text(
                            text = lastDriveBackupStatus,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("nexus_export_drive_status_text")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatExportScrollablePreviewCard(
    previewModel: ChatSessionTranscriptExporter.ChatExportPreviewModel,
    selectedFormat: ChatExportFormat,
    selectedPdfFontStyle: PdfFontStyle
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.nexus_chat_export_preview_label),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(R.string.nexus_chat_export_preview_subtitle),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 110.dp, max = 176.dp),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            val previewScrollState = rememberScrollState()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(previewScrollState)
                    .padding(12.dp)
                    .testTag("nexus_chat_export_preview_window"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (selectedFormat == ChatExportFormat.PLAIN_TEXT) {
                    Text(
                        text = previewModel.plainTextPreview,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace
                        ),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                } else {
                    // Formatted PDF Document Sheet Preview
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(4.dp)
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = previewModel.title,
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontFamily = selectedPdfFontStyle.composeFontFamily
                                    ),
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(
                                        R.string.nexus_chat_export_preview_meta_exported,
                                        previewModel.exportedLabel
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = stringResource(
                                        R.string.nexus_chat_export_message_count,
                                        previewModel.messageCount
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (previewModel.wakeWord.isNotBlank()) {
                                    Text(
                                        text = stringResource(
                                            R.string.nexus_chat_export_preview_meta_wake,
                                            previewModel.wakeWord
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                previewModel.createdLabel?.let { created ->
                                    Text(
                                        text = stringResource(
                                            R.string.nexus_chat_export_preview_meta_created,
                                            created
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    previewModel.turns.forEachIndexed { index, turn ->
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = turn.senderLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (turn.isUser) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.tertiary
                                    }
                                )
                                Text(
                                    text = "• ${turn.formattedTimestamp}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = turn.bodyText,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = selectedPdfFontStyle.composeFontFamily
                                ),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        if (index < previewModel.turns.lastIndex) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentExportsSection(
    recentExports: List<ChatSessionTranscriptExporter.RecentChatExportEntry>,
    selectedIds: Set<String>,
    enabled: Boolean,
    onToggleSelection: (String) -> Unit,
    onToggleSelectAll: () -> Unit,
    onBulkZipSave: () -> Unit,
    onBulkZipShare: () -> Unit,
    onOpenBatchRename: () -> Unit,
    onOpenRecentExport: (ChatSessionTranscriptExporter.RecentChatExportEntry) -> Unit,
    onRedownloadRecentExport: (ChatSessionTranscriptExporter.RecentChatExportEntry) -> Unit,
    onShareRecentExport: (ChatSessionTranscriptExporter.RecentChatExportEntry) -> Unit
) {
    val dateFormatter = remember {
        SimpleDateFormat("MMM d, HH:mm", Locale.US)
    }
    val selectedVisibleCount = recentExports.count { it.id in selectedIds }
    val allSelected = recentExports.isNotEmpty() && selectedVisibleCount == recentExports.size

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("nexus_chat_export_recent_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.History,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(R.string.nexus_chat_export_recent_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (recentExports.isNotEmpty()) {
                    TextButton(
                        onClick = onToggleSelectAll,
                        enabled = enabled,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("nexus_recent_export_select_all_button")
                    ) {
                        Text(
                            text = if (allSelected) {
                                stringResource(R.string.nexus_chat_export_recent_clear_selection)
                            } else {
                                stringResource(R.string.nexus_chat_export_recent_select_all)
                            },
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Text(
                        text = stringResource(
                            R.string.nexus_chat_export_recent_count,
                            recentExports.size
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
        }

        if (selectedVisibleCount > 0) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("nexus_chat_export_bulk_bar"),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(
                                R.string.nexus_chat_export_recent_selected_count,
                                selectedVisibleCount
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalButton(
                            onClick = onOpenBatchRename,
                            enabled = enabled,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("nexus_bulk_rename_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.nexus_chat_export_bulk_rename),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onBulkZipShare,
                            enabled = enabled,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("nexus_bulk_zip_share_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.nexus_chat_export_bulk_share_zip),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Button(
                            onClick = onBulkZipSave,
                            enabled = enabled,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("nexus_bulk_zip_save_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Save,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.nexus_chat_export_bulk_save_zip),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        if (recentExports.isEmpty()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("nexus_chat_export_recent_empty"),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            ) {
                Text(
                    text = stringResource(R.string.nexus_chat_export_recent_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp)
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("nexus_chat_export_recent_list"),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                recentExports.forEachIndexed { index, entry ->
                    val isChecked = entry.id in selectedIds
                    val sizeLabel = remember(entry.byteSize) {
                        ChatSessionTranscriptExporter.formatByteSizeLabel(entry.byteSize)
                    }
                    val timeLabel = remember(entry.exportedAtMs) {
                        dateFormatter.format(Date(entry.exportedAtMs.coerceAtLeast(0L)))
                    }
                    val formatTag = if (entry.format == ChatExportFormat.PDF) "PDF" else "TXT"
                    val checkboxCd = stringResource(
                        R.string.nexus_chat_export_recent_checkbox_cd,
                        entry.fileName
                    )

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .semantics { role = Role.Button }
                            .clickable(
                                enabled = enabled,
                                onClickLabel = "Open ${entry.fileName}",
                                onClick = { onOpenRecentExport(entry) }
                            )
                            .testTag("nexus_recent_export_item_$index"),
                        shape = RoundedCornerShape(12.dp),
                        color = if (isChecked) {
                            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        border = BorderStroke(
                            width = if (isChecked) 1.5.dp else 1.dp,
                            color = if (isChecked) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            }
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 2.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Checkbox(
                                checked = isChecked,
                                onCheckedChange = { onToggleSelection(entry.id) },
                                enabled = enabled,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .semantics { contentDescription = checkboxCd }
                                    .testTag("nexus_recent_export_checkbox_$index")
                            )

                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = if (entry.format == ChatExportFormat.PDF) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.secondaryContainer
                                }
                            ) {
                                Text(
                                    text = formatTag,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (entry.format == ChatExportFormat.PDF) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    },
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = entry.fileName,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${entry.chatTitle} • ${entry.messageCount} msgs • $sizeLabel • $timeLabel",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            IconButton(
                                onClick = { onRedownloadRecentExport(entry) },
                                enabled = enabled,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("nexus_recent_export_download_$index")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FileDownload,
                                    contentDescription = stringResource(
                                        R.string.nexus_chat_export_recent_redownload_cd,
                                        entry.fileName
                                    ),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            IconButton(
                                onClick = { onShareRecentExport(entry) },
                                enabled = enabled,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("nexus_recent_export_share_$index")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Share,
                                    contentDescription = stringResource(
                                        R.string.nexus_chat_export_recent_share_cd,
                                        entry.fileName
                                    ),
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BatchRenameDialog(
    selectedEntries: List<ChatSessionTranscriptExporter.RecentChatExportEntry>,
    allRecentEntries: List<ChatSessionTranscriptExporter.RecentChatExportEntry>,
    onConfirmApply: (List<BatchRenamePreviewItem>) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedConvention by remember { mutableStateOf(BatchRenameConvention.DATE_PREFIX) }
    var customPrefix by remember { mutableStateOf("") }
    var customSuffix by remember { mutableStateOf("Reviewed") }
    var customPattern by remember { mutableStateOf("{date}_{title}_{index}{suffix}") }

    val previewItems = remember(
        selectedEntries,
        allRecentEntries,
        selectedConvention,
        customPrefix,
        customSuffix,
        customPattern
    ) {
        RecentExportsBatchRenamer.buildPreviewList(
            targetEntries = selectedEntries,
            allRecentEntries = allRecentEntries,
            convention = selectedConvention,
            customPrefix = customPrefix,
            customSuffix = customSuffix,
            customPattern = customPattern
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .widthIn(max = 520.dp)
                .testTag("nexus_batch_rename_dialog"),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp,
            shadowElevation = 12.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.nexus_batch_rename_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(
                                R.string.nexus_batch_rename_subtitle,
                                selectedEntries.size
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("nexus_batch_rename_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.nexus_batch_rename_cancel_button)
                        )
                    }
                }

                // Naming Convention Preset Grid (2x2 for Note 20 & IdeaTab responsiveness)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.nexus_batch_rename_convention_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    BatchRenameConvention.entries.chunked(2).forEach { rowConventions ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowConventions.forEach { convention ->
                                val isSelected = selectedConvention == convention
                                val tag = "nexus_batch_rename_convention_${convention.name.lowercase()}"
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(10.dp))
                                        .selectable(
                                            selected = isSelected,
                                            role = Role.RadioButton,
                                            onClick = { selectedConvention = convention }
                                        )
                                        .testTag(tag),
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerLow
                                    },
                                    border = BorderStroke(
                                        width = if (isSelected) 1.5.dp else 1.dp,
                                        color = if (isSelected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.outlineVariant
                                        }
                                    )
                                ) {
                                    Box(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = convention.displayLabel,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isSelected) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Text(
                        text = selectedConvention.description,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Template Inputs
                OutlinedTextField(
                    value = customPrefix,
                    onValueChange = { customPrefix = it },
                    label = { Text(stringResource(R.string.nexus_batch_rename_prefix_label)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("nexus_batch_rename_prefix_input")
                )

                if (selectedConvention == BatchRenameConvention.CUSTOM_SUFFIX ||
                    selectedConvention == BatchRenameConvention.CUSTOM_PATTERN ||
                    selectedConvention == BatchRenameConvention.DATE_PREFIX ||
                    selectedConvention == BatchRenameConvention.TIMESTAMP_PREFIX
                ) {
                    OutlinedTextField(
                        value = customSuffix,
                        onValueChange = { customSuffix = it },
                        label = { Text(stringResource(R.string.nexus_batch_rename_suffix_label)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("nexus_batch_rename_suffix_input")
                    )
                }

                if (selectedConvention == BatchRenameConvention.CUSTOM_PATTERN) {
                    OutlinedTextField(
                        value = customPattern,
                        onValueChange = { customPattern = it },
                        label = { Text(stringResource(R.string.nexus_batch_rename_pattern_label)) },
                        supportingText = {
                            Text(stringResource(R.string.nexus_batch_rename_pattern_hint))
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("nexus_batch_rename_pattern_input")
                    )
                }

                // Live Before -> After Filenames Preview
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.nexus_batch_rename_preview_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 84.dp, max = 180.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp)
                                .testTag("nexus_batch_rename_preview_list"),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            previewItems.forEachIndexed { idx, item ->
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = item.oldFileName,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "→ ${item.newFileName}",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontFamily = FontFamily.Monospace
                                        ),
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("nexus_batch_rename_preview_new_$idx")
                                    )
                                }
                                if (idx < previewItems.lastIndex) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                    )
                                }
                            }
                        }
                    }
                }

                // Action Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("nexus_batch_rename_cancel_button")
                    ) {
                        Text(stringResource(R.string.nexus_batch_rename_cancel_button))
                    }
                    Button(
                        onClick = { onConfirmApply(previewItems) },
                        enabled = previewItems.any { !it.isUnchanged },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("nexus_batch_rename_apply_button")
                    ) {
                        Text(stringResource(R.string.nexus_batch_rename_apply_button))
                    }
                }
            }
        }
    }
}
