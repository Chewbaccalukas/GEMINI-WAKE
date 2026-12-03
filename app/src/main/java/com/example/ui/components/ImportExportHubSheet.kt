package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.nexus.engine.ChatSessionTranscriptExporter
import com.example.nexus.engine.SingleChatZipExporter
import com.example.util.LocalPinnedTurnsStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Unified 100% Local Import & Export Hub sheet.
 * Shows explicit device storage paths (`filesDir/exports/` + SAF save picker badge),
 * single-chat `.zip` bundle export with optional local attachment embedding prompt,
 * `.zip`/`.pdf`/transcript offline import triggers, and saved local export archives.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ImportExportHubSheet(
    isOpen: Boolean,
    activeChat: ChatSession?,
    activeChatMessages: List<ChatMessage>,
    onDismiss: () -> Unit,
    onExportActiveChatZip: (includeLocalAttachments: Boolean, saveViaSaf: Boolean) -> Unit,
    onExportActiveChatTxt: () -> Unit,
    onOpenJsonCsvBackupDialog: () -> Unit,
    onImportFileOrZipOrPdf: () -> Unit,
    onOpenPasteImportDialog: () -> Unit,
    onShareLocalExportFile: (File) -> Unit,
    onSaveLocalExportViaSaf: (File) -> Unit,
    onOpenAndSplitPdf: () -> Unit = {},
    onPreviewSavedPdf: (File) -> Unit = {}
) {
    if (!isOpen) return

    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val exportsDir = remember(context) { SingleChatZipExporter.getExportsDir(context) }
    var refreshTick by remember { mutableStateOf(0) }
    val savedExports = remember(context, isOpen, refreshTick) {
        SingleChatZipExporter.listSavedLocalExports(context)
    }
    val localAttachments = remember(activeChat?.id, activeChatMessages) {
        if (activeChat != null) {
            SingleChatZipExporter.findLocalAttachmentsForChat(context, activeChatMessages)
        } else {
            emptyList()
        }
    }
    val activePinsCount = remember(activeChat?.id) {
        activeChat?.id?.let { LocalPinnedTurnsStore.getActivePinsForChat(context, it).size } ?: 0
    }

    var showZipAttachmentConfirmDialog by remember { mutableStateOf(false) }
    var pendingSaveViaSaf by remember { mutableStateOf(false) }

    val triggerExportZipFlow: (saveViaSaf: Boolean) -> Unit = { saveViaSaf ->
        if (localAttachments.isNotEmpty()) {
            pendingSaveViaSaf = saveViaSaf
            showZipAttachmentConfirmDialog = true
        } else {
            onExportActiveChatZip(false, saveViaSaf)
            refreshTick++
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("import_export_hub_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 720.dp)
                .align(Alignment.CenterHorizontally)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.FolderOpen,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Column {
                        Text(
                            text = "Import & Export Hub",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "100% Offline Local Storage • SAF Save Picker • ZIP & PDF",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("import_export_hub_close_button")
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close Import & Export Hub")
                }
            }

            // Explicit on-device path + SAF badge
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Local Exports Directory:",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = exportsDir.absolutePath,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "App-private flash (`filesDir/exports/`) + Android SAF Save Picker supported offline.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Section 1: Export Active Chat as ZIP
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = activeChat?.let { "Export \"${it.title}\"" } ?: "Export Workspace",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    if (activeChat != null) {
                        Text(
                            text = "ZIP bundle includes transcript.md, transcript.json, pinned_turns.json ($activePinsCount pins), and attachments_manifest.json" +
                                if (localAttachments.isNotEmpty()) " (+ ${localAttachments.size} optional local attachments)." else ".",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (activeChat != null) {
                            Button(
                                onClick = { triggerExportZipFlow(true) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("hub_export_chat_zip_saf_button")
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Export Chat as ZIP (SAF)")
                            }
                            OutlinedButton(
                                onClick = { triggerExportZipFlow(false) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("hub_export_chat_zip_local_button")
                            ) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Save ZIP Locally")
                            }
                            OutlinedButton(
                                onClick = {
                                    onDismiss()
                                    onExportActiveChatTxt()
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("hub_export_chat_txt_button")
                            ) {
                                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Share .txt")
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                onOpenJsonCsvBackupDialog()
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("hub_open_json_csv_backup_button")
                        ) {
                            Text("JSON / CSV Telemetry")
                        }
                    }
                }
            }

            // Section 2: Import ZIP / PDF / Transcript
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Import Offline Chats & PDF Tools",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Pick a .zip archive, import a document into SQLite, paste transcript text, or open any local .pdf to split pages and extract .md/.txt offline.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = {
                                onDismiss()
                                onImportFileOrZipOrPdf()
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("hub_import_file_zip_pdf_button")
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Pick ZIP / PDF / File")
                        }
                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                onOpenAndSplitPdf()
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("hub_open_split_pdf_button")
                        ) {
                            Icon(Icons.Default.Compress, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Open & Split PDF")
                        }
                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                onOpenPasteImportDialog()
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("hub_paste_import_button")
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Paste Transcript / Link")
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            Text(
                text = "Saved Local Exports (${savedExports.size})",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
            )
            if (savedExports.isEmpty()) {
                Text(
                    text = "No local exports saved in filesDir/exports/ yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .testTag("hub_saved_exports_list"),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 12.dp)
                ) {
                    items(items = savedExports, key = { it.absolutePath }) { file ->
                        val timeText = remember(file.lastModified()) {
                            SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(file.lastModified()))
                        }
                        val sizeText = remember(file.length()) {
                            ChatSessionTranscriptExporter.formatByteSizeLabel(file.length())
                        }
                        val isPdfFile = file.extension.equals("pdf", ignoreCase = true)
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = file.name,
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "$sizeText • $timeText",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    if (isPdfFile) {
                                        IconButton(
                                            onClick = {
                                                onDismiss()
                                                onPreviewSavedPdf(file)
                                            },
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("hub_split_pdf_${file.name}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Compress,
                                                contentDescription = "Preview and split PDF",
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = { onSaveLocalExportViaSaf(file) },
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("hub_save_saf_${file.name}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Download,
                                            contentDescription = "Save export via SAF",
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    IconButton(
                                        onClick = { onShareLocalExportFile(file) },
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("hub_share_${file.name}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Share,
                                            contentDescription = "Share local export",
                                            tint = MaterialTheme.colorScheme.primary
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

    if (showZipAttachmentConfirmDialog) {
        val totalBytesLabel = ChatSessionTranscriptExporter.formatByteSizeLabel(
            localAttachments.sumOf { it.sizeBytes }
        )
        AlertDialog(
            onDismissRequest = { showZipAttachmentConfirmDialog = false },
            modifier = Modifier.testTag("zip_embed_attachments_dialog"),
            title = { Text("Include Local Attachments?") },
            text = {
                Text(
                    "${localAttachments.size} offline attachment file(s) ($totalBytesLabel) are available on disk for this chat.\n\nWould you like to embed them inside `attachments/` in the ZIP bundle, or export transcripts + pinned turns + attachment metadata only?"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showZipAttachmentConfirmDialog = false
                        onExportActiveChatZip(true, pendingSaveViaSaf)
                        refreshTick++
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("zip_embed_attachments_yes")
                ) {
                    Text("Include Attachments")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showZipAttachmentConfirmDialog = false
                        onExportActiveChatZip(false, pendingSaveViaSaf)
                        refreshTick++
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("zip_embed_attachments_no")
                ) {
                    Text("Metadata Only")
                }
            }
        )
    }
}
