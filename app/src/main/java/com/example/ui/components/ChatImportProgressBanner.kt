package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.importer.CloudUploadStreamStatus
import com.example.importer.ImportProgressState
import com.example.importer.ZipChatImportPipeline
import kotlinx.coroutines.delay

/**
 * Animated top banner displaying live chat archive import progress, percentage, and Cancel action,
 * PLUS dedicated separate visual progress bars for:
 * 1. Offline-first local `.zip` chunked Room SQLite ingestion streams ([ZipChatImportPipeline.activeLocalStreams])
 * 2. Optional background Cloud Firestore chunked upload streams ([ZipChatImportPipeline.activeCloudStreams])
 *    with manual Retry Upload support on offline/error states.
 */
@Composable
fun ChatImportProgressBanner(
    progressState: ImportProgressState,
    onCancelImport: () -> Unit,
    onOpenImportedChat: ((Long) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val localZipStreams by ZipChatImportPipeline.activeLocalStreams.collectAsState()
    val cloudZipStreams by ZipChatImportPipeline.activeCloudStreams.collectAsState()
    val lastCompletedNotice by ZipChatImportPipeline.lastCompletedImportNotice.collectAsState()

    var dismissedCompletionKey by remember { mutableStateOf<String?>(null) }
    val resolvedCompletedChatId = lastCompletedNotice?.chatId?.takeIf { it > 0L }
        ?: progressState.completedChatId?.takeIf { it > 0L }
    val resolvedImportedCount = lastCompletedNotice?.importedMessages
        ?: progressState.importedCount
    val resolvedCompletedTitle = lastCompletedNotice?.chatTitle?.takeIf { it.isNotBlank() }
        ?: progressState.fileName.substringBeforeLast('.').takeIf { it.isNotBlank() }

    val currentCompletionKey = remember(
        lastCompletedNotice?.noticeId,
        resolvedCompletedChatId,
        resolvedImportedCount,
        progressState.isImporting,
        progressState.error
    ) {
        when {
            lastCompletedNotice != null -> lastCompletedNotice!!.noticeId
            !progressState.isImporting && resolvedImportedCount > 0 && progressState.error == null ->
                "${resolvedCompletedChatId}_$resolvedImportedCount"
            else -> null
        }
    }

    val showCompletion = currentCompletionKey != null && currentCompletionKey != dismissedCompletionKey

    Column(modifier = modifier.fillMaxWidth()) {
        AnimatedVisibility(
            visible = progressState.isImporting,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier.fillMaxWidth()
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .testTag("chat_import_progress_banner"),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.5.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "Importing Chat Archive...",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Text(
                                    text = progressState.statusMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                )
                            }
                        }

                        TextButton(
                            onClick = onCancelImport,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("cancel_import_btn")
                        ) {
                            Text(
                                text = "Cancel",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }

                    LinearProgressIndicator(
                        progress = { progressState.percentage.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .testTag("import_progress_bar"),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                }
            }
        }

        // Separate Visual Progress Bars for Active Local Offline-First ZIP Chunk Streams
        localZipStreams.filter { it.isRunning || it.error != null }.forEach { localStream ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 5.dp)
                    .testTag("zip_local_stream_card_${localStream.streamId}"),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Storage,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "Local Room ZIP Stream: ${localStream.archiveFileName}",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Text(
                                    text = localStream.error ?: localStream.statusMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (localStream.error != null) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                                    }
                                )
                            }
                        }
                        if (!localStream.isRunning) {
                            IconButton(
                                onClick = { ZipChatImportPipeline.dismissCompletedStreams() },
                                modifier = Modifier
                                    .size(48.dp)
                                    .minimumInteractiveComponentSize()
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Dismiss ZIP Local Stream"
                                )
                            }
                        }
                    }

                    LinearProgressIndicator(
                        progress = { localStream.percentage.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .testTag("zip_local_stream_progress_${localStream.streamId}"),
                        color = MaterialTheme.colorScheme.secondary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                }
            }
        }

        // Separate Visual Progress Bars for Optional Background Cloud Firestore Upload Streams + Retry
        cloudZipStreams.forEach { cloudStream ->
            val isErrorOrPaused = cloudStream.status == CloudUploadStreamStatus.FAILED_RETRYABLE ||
                cloudStream.status == CloudUploadStreamStatus.PAUSED_OFFLINE_OR_AUTH
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 5.dp)
                    .testTag("zip_cloud_stream_card_${cloudStream.streamId}"),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (isErrorOrPaused) {
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f)
                    } else {
                        MaterialTheme.colorScheme.tertiaryContainer
                    }
                ),
                border = BorderStroke(
                    1.dp,
                    if (isErrorOrPaused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CloudUpload,
                                contentDescription = null,
                                tint = if (isErrorOrPaused) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onTertiaryContainer
                                },
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "Cloud Sync: ${cloudStream.chatTitle} (${cloudStream.uploadedMessages}/${cloudStream.totalMessages})",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = cloudStream.errorMessage ?: cloudStream.statusMessage,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }

                        if (cloudStream.canRetry) {
                            FilledTonalButton(
                                onClick = {
                                    ZipChatImportPipeline.retryCloudUploadAsync(context, cloudStream.streamId)
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("zip_cloud_retry_btn_${cloudStream.streamId}")
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Retry")
                            }
                        }

                        if (cloudStream.status != CloudUploadStreamStatus.UPLOADING) {
                            IconButton(
                                onClick = { ZipChatImportPipeline.dismissCloudStream(cloudStream.streamId) },
                                modifier = Modifier
                                    .size(48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("zip_cloud_dismiss_btn_${cloudStream.streamId}")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Dismiss Cloud Upload Stream",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    LinearProgressIndicator(
                        progress = { cloudStream.percentage.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .testTag("zip_cloud_stream_progress_${cloudStream.streamId}"),
                        color = if (isErrorOrPaused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = showCompletion && !progressState.isImporting,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier.fillMaxWidth()
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .testTag("chat_import_completion_banner"),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = androidx.compose.ui.graphics.Color(0xFF0A0D12)
                ),
                border = BorderStroke(1.dp, androidx.compose.ui.graphics.Color(0xFF10B981))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "Import Successful",
                            tint = androidx.compose.ui.graphics.Color(0xFF10B981),
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = if (!resolvedCompletedTitle.isNullOrBlank()) {
                                    "Imported: $resolvedCompletedTitle"
                                } else {
                                    "Import Finished"
                                },
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = androidx.compose.ui.graphics.Color(0xFFE2E8F0)
                            )
                            Text(
                                text = "Saved $resolvedImportedCount messages • Ready at top of All",
                                style = MaterialTheme.typography.bodySmall,
                                color = androidx.compose.ui.graphics.Color(0xFF94A3B8)
                            )
                        }
                    }

                    if (resolvedCompletedChatId != null && onOpenImportedChat != null) {
                        FilledTonalButton(
                            onClick = {
                                val targetId = resolvedCompletedChatId
                                dismissedCompletionKey = currentCompletionKey
                                ZipChatImportPipeline.dismissCompletedImportNotice(lastCompletedNotice?.noticeId)
                                onOpenImportedChat(targetId)
                            },
                            colors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(
                                containerColor = androidx.compose.ui.graphics.Color(0xFF00E5FF),
                                contentColor = androidx.compose.ui.graphics.Color(0xFF0A0D12)
                            ),
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("open_imported_chat_button")
                        ) {
                            Text(
                                text = "Open Imported Chat",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            dismissedCompletionKey = currentCompletionKey
                            ZipChatImportPipeline.dismissCompletedImportNotice(lastCompletedNotice?.noticeId)
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("dismiss_import_completion_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Dismiss Confirmation",
                            tint = androidx.compose.ui.graphics.Color(0xFF94A3B8),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}
