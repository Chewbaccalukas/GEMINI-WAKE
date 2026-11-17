package com.example.ui.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.DarkSurfaceBorder
import com.example.ui.theme.DarkSurfaceVariant
import com.example.ui.theme.GeminiCyanContainer
import com.example.ui.theme.GeminiCyanPrimary
import com.example.ui.theme.ListeningPulseColor
import com.example.ui.theme.StudioBarAmber
import com.example.ui.theme.StudioBarCrimson
import com.example.ui.theme.StudioBarEmerald
import com.example.ui.theme.StudioBarTrackSlate
import com.example.ui.theme.StudioBarWatermarkTick
import com.example.ui.theme.StudioCyanAccent
import com.example.ui.theme.StudioDirAdventureColor
import com.example.ui.theme.StudioDirCameraColor
import com.example.ui.theme.StudioDirClipboardColor
import com.example.ui.theme.StudioDirDocColor
import com.example.ui.theme.StudioDirPhotoColor
import com.example.util.LocalStorageQuotaMonitor
import com.example.util.StudioStorageBreakdown
import com.example.util.StudioStorageLifecycleLogger
import com.example.util.StudioStorageLogHelper
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Computes the clamped `[0f, 1f]` proportional fill ratio for Studio storage usage.
 */
fun computeStudioStorageFillFraction(usedBytes: Long, totalBytes: Long): Float {
    if (totalBytes <= 0L) {
        return if (usedBytes > 0L) 1f else 0f
    }
    return (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
}

/**
 * Resolves the Studio storage bar fill color by threshold:
 * - Emerald (`#10B981`) when `< 80%`
 * - Amber (`#F59E0B`) when `80%..94%` (`>= 0.80f && < 0.95f`)
 * - Crimson (`#EF4444`) when `>= 95%` (`>= 0.95f`)
 */
fun resolveStudioStorageBarColor(fillFraction: Float): Color {
    val clamped = fillFraction.coerceIn(0f, 1f)
    return when {
        clamped >= 0.95f -> StudioBarCrimson
        clamped >= 0.80f -> StudioBarAmber
        else -> StudioBarEmerald
    }
}

private fun formatStudioMegabytes(bytes: Long): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    return if (safeBytes % LocalStorageQuotaMonitor.BYTES_PER_MB == 0L) {
        (safeBytes / LocalStorageQuotaMonitor.BYTES_PER_MB).toString()
    } else {
        String.format(
            Locale.US,
            "%.1f",
            safeBytes.toDouble() / LocalStorageQuotaMonitor.BYTES_PER_MB.toDouble()
        )
    }
}

internal fun formatExactDirectoryMegabytes(bytes: Long): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    if (safeBytes == 0L) return "0.0"
    val mb = safeBytes.toDouble() / LocalStorageQuotaMonitor.BYTES_PER_MB.toDouble()
    return when {
        safeBytes % LocalStorageQuotaMonitor.BYTES_PER_MB == 0L ->
            String.format(Locale.US, "%.1f", mb)
        (safeBytes * 10L) % LocalStorageQuotaMonitor.BYTES_PER_MB == 0L ->
            String.format(Locale.US, "%.1f", mb)
        else ->
            String.format(Locale.US, "%.2f", mb)
    }
}

private data class StudioTrackedDirRowModel(
    val key: String,
    val label: String,
    val bytes: Long,
    val color: Color
)

/**
 * Rounded proportional Canvas bar chart displaying Used vs Total allocated Studio storage
 * alongside a crisp vertical marker tick at the 80% High-Water Mark.
 */
@Composable
fun StudioStorageProportionalBarChart(
    usedBytes: Long,
    totalBytes: Long,
    modifier: Modifier = Modifier
) {
    val fillFraction = computeStudioStorageFillFraction(usedBytes = usedBytes, totalBytes = totalBytes)
    val fillColor = resolveStudioStorageBarColor(fillFraction)
    val accessibilityDesc = stringResource(R.string.settings_studio_storage_bar_content_desc)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(20.dp)
            .semantics { contentDescription = accessibilityDesc }
            .testTag("studio_storage_canvas_bar")
    ) {
        val trackSize = Size(width = size.width, height = size.height)
        val radius = CornerRadius(x = size.height / 2f, y = size.height / 2f)

        // 1. Total Allocated background track in deep slate (#1E293B)
        drawRoundRect(
            color = StudioBarTrackSlate,
            topLeft = Offset.Zero,
            size = trackSize,
            cornerRadius = radius
        )

        // 2. Proportional Used fill clipped cleanly inside the rounded track pill
        if (fillFraction > 0f && size.width > 0f) {
            val clipTrackPath = Path().apply {
                addRoundRect(RoundRect(rect = Rect(Offset.Zero, trackSize), cornerRadius = radius))
            }
            clipPath(clipTrackPath) {
                val fillWidth = (size.width * fillFraction).coerceIn(2f, size.width)
                drawRoundRect(
                    color = fillColor,
                    topLeft = Offset.Zero,
                    size = Size(width = fillWidth, height = size.height),
                    cornerRadius = radius
                )
            }
        }

        // 3. Crisp vertical marker tick at the 80% High-Water Mark
        val watermarkX = size.width * 0.80f
        drawLine(
            color = StudioBarWatermarkTick,
            start = Offset(x = watermarkX, y = 0f),
            end = Offset(x = watermarkX, y = size.height),
            strokeWidth = 2.dp.toPx()
        )
    }
}

/**
 * Displays exact space consumed (MB + percentage share) across each of the five tracked
 * Studio cache directories (`camera`, `clipboard`, `photo`, `doc`, `adventure`) using a
 * multi-segment proportional color bar and individual segmented color rows.
 */
@Composable
fun StudioDirectorySpaceBreakdown(
    breakdown: StudioStorageBreakdown,
    modifier: Modifier = Modifier
) {
    val rows = listOf(
        StudioTrackedDirRowModel(
            key = "camera",
            label = stringResource(R.string.settings_studio_dir_camera),
            bytes = breakdown.cameraClipsBytes.coerceAtLeast(0L),
            color = StudioDirCameraColor
        ),
        StudioTrackedDirRowModel(
            key = "clipboard",
            label = stringResource(R.string.settings_studio_dir_clipboard),
            bytes = breakdown.videoClipboardBytes.coerceAtLeast(0L),
            color = StudioDirClipboardColor
        ),
        StudioTrackedDirRowModel(
            key = "photo",
            label = stringResource(R.string.settings_studio_dir_photo),
            bytes = breakdown.photoBufferBytes.coerceAtLeast(0L),
            color = StudioDirPhotoColor
        ),
        StudioTrackedDirRowModel(
            key = "doc",
            label = stringResource(R.string.settings_studio_dir_doc),
            bytes = breakdown.docBufferBytes.coerceAtLeast(0L),
            color = StudioDirDocColor
        ),
        StudioTrackedDirRowModel(
            key = "adventure",
            label = stringResource(R.string.settings_studio_dir_adventure),
            bytes = breakdown.adventureCacheBytes.coerceAtLeast(0L),
            color = StudioDirAdventureColor
        )
    )
    val fiveDirTotalBytes = rows.sumOf { it.bytes }
    val barContentDesc = stringResource(R.string.settings_studio_breakdown_bar_desc)

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = StudioBarTrackSlate.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, DarkSurfaceBorder),
        modifier = modifier
            .fillMaxWidth()
            .testTag("studio_five_dir_breakdown_section")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.settings_studio_breakdown_header),
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
            )

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .semantics { contentDescription = barContentDesc }
                    .testTag("studio_five_dir_segmented_bar")
            ) {
                val fullSize = Size(width = size.width, height = size.height)
                val radius = CornerRadius(x = size.height / 2f, y = size.height / 2f)
                drawRoundRect(
                    color = StudioBarTrackSlate,
                    topLeft = Offset.Zero,
                    size = fullSize,
                    cornerRadius = radius
                )
                if (fiveDirTotalBytes > 0L && size.width > 0f) {
                    val clipTrack = Path().apply {
                        addRoundRect(RoundRect(rect = Rect(Offset.Zero, fullSize), cornerRadius = radius))
                    }
                    clipPath(clipTrack) {
                        var cursorX = 0f
                        rows.forEach { item ->
                            if (item.bytes > 0L) {
                                val segWidth = (size.width * (item.bytes.toFloat() / fiveDirTotalBytes.toFloat()))
                                    .coerceAtLeast(2f)
                                drawRect(
                                    color = item.color,
                                    topLeft = Offset(x = cursorX, y = 0f),
                                    size = Size(
                                        width = segWidth.coerceAtMost((size.width - cursorX).coerceAtLeast(0f)),
                                        height = size.height
                                    )
                                )
                                cursorX += segWidth
                            }
                        }
                    }
                }
            }

            rows.forEach { item ->
                val sharePercent = if (fiveDirTotalBytes <= 0L) {
                    0
                } else {
                    ((item.bytes.toDouble() * 100.0) / fiveDirTotalBytes.toDouble())
                        .roundToInt()
                        .coerceIn(0, 100)
                }
                val mbFormatted = formatExactDirectoryMegabytes(item.bytes)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("studio_dir_row_${item.key}"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(item.color)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = item.label,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = stringResource(
                            R.string.settings_studio_dir_mb_and_share,
                            mbFormatted,
                            sharePercent
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold
                        ),
                        modifier = Modifier.testTag("studio_dir_value_${item.key}")
                    )
                }
            }
        }
    }
}

/**
 * Modal dialog displaying the local `studio_storage_lifecycle.log` contents with
 * **Copy**, **Clear**, and **Close** actions.
 */
@Composable
fun StudioStorageLogViewerDialog(
    logText: String,
    onCopy: () -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
    onShare: (() -> Unit)? = null
) {
    val displayBody = logText.ifBlank {
        stringResource(R.string.settings_studio_log_empty_message)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("studio_storage_log_dialog"),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.settings_studio_log_dialog_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = stringResource(R.string.settings_studio_log_dialog_subtitle),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        text = {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("studio_storage_log_box")
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    Text(
                        text = displayBody,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("studio_storage_log_content_text")
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (onShare != null) {
                    OutlinedButton(
                        onClick = onShare,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("studio_storage_log_share_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(stringResource(R.string.settings_studio_log_share_button))
                    }
                }
                OutlinedButton(
                    onClick = onClear,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("studio_storage_log_clear_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.settings_studio_log_clear_button))
                }
                Button(
                    onClick = onCopy,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("studio_storage_log_copy_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.settings_studio_log_copy_button))
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("studio_storage_log_close_button")
            ) {
                Text(stringResource(R.string.settings_studio_log_close_button))
            }
        }
    )
}

/**
 * Settings card for viewing and updating the Jetpack DataStore-backed
 * `local_studio_storage_limit_mb` ceiling (default 1536 MB / 1.5 GB), displaying:
 * - [StudioStorageProportionalBarChart] + Used/Total/Percentage + free partition readout
 * - [StudioDirectorySpaceBreakdown] across the 5 tracked Studio directories
 * - Wi-Fi Only Drive Offload switch & Sync & Prune Now action
 * - On-device Storage Lifecycle Log viewer dialog (**Copy** / **Clear**) and shortcut to
 *   the dedicated Settings **Diagnostics** tab
 */
@Composable
fun StorageLimitSettingsCard(
    currentLimitMb: Long,
    onLimitChanged: (Long) -> Unit,
    modifier: Modifier = Modifier,
    usageBreakdown: StudioStorageBreakdown? = null,
    usedStudioCacheBytes: Long? = null,
    storageLimitBytes: Long? = null,
    availableStorageBytes: Long? = null,
    wifiOnlyOffload: Boolean = true,
    onWifiOnlyOffloadChanged: (Boolean) -> Unit = {},
    onSyncAndPruneNow: () -> Unit = {},
    onOpenDiagnosticsTab: (() -> Unit)? = null
) {
    val context = LocalContext.current
    var isEditing by remember { mutableStateOf(false) }
    var inputText by remember(currentLimitMb) { mutableStateOf(currentLimitMb.toString()) }
    var showStorageLogDialog by remember { mutableStateOf(false) }
    var storageLogSnapshot by remember { mutableStateOf("") }

    val effectiveUsedBytes = usedStudioCacheBytes
        ?: usageBreakdown?.usedStudioCacheBytes
        ?: 0L
    val effectiveTotalBytes = storageLimitBytes
        ?: usageBreakdown?.storageLimitBytes
        ?: (currentLimitMb.coerceAtLeast(0L) * LocalStorageQuotaMonitor.BYTES_PER_MB)
    val effectiveAvailableBytes = availableStorageBytes
        ?: usageBreakdown?.availableStorageBytes
        ?: 0L

    val fillFraction = computeStudioStorageFillFraction(
        usedBytes = effectiveUsedBytes,
        totalBytes = effectiveTotalBytes
    )
    val statusAccentColor = resolveStudioStorageBarColor(fillFraction)
    val usedMbText = formatStudioMegabytes(effectiveUsedBytes)
    val totalMbValue = if (effectiveTotalBytes > 0L) {
        effectiveTotalBytes / LocalStorageQuotaMonitor.BYTES_PER_MB
    } else {
        currentLimitMb.coerceAtLeast(0L)
    }
    val usagePercentInt = if (effectiveTotalBytes <= 0L) {
        if (effectiveUsedBytes > 0L) 100 else 0
    } else {
        ((effectiveUsedBytes.toDouble() * 100.0) / effectiveTotalBytes.toDouble())
            .toInt()
            .coerceIn(0, 100)
    }
    val freeGbText = String.format(
        Locale.US,
        "%.2f",
        effectiveAvailableBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
    )

    if (showStorageLogDialog) {
        StudioStorageLogViewerDialog(
            logText = storageLogSnapshot,
            onCopy = {
                StudioStorageLogHelper.copyToClipboard(
                    context = context,
                    logTextOverride = storageLogSnapshot
                )
                Toast.makeText(
                    context,
                    "Studio storage log copied to clipboard!",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onClear = {
                StudioStorageLogHelper.clearLog(context)
                storageLogSnapshot = ""
                Toast.makeText(
                    context,
                    "Studio storage log cleared.",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onDismiss = { showStorageLogDialog = false },
            onShare = {
                runCatching {
                    context.startActivity(
                        StudioStorageLogHelper.createShareLogFileIntent(
                            context = context,
                            logTextOverride = storageLogSnapshot
                        )
                    )
                }
            }
        )
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(8.dp)
            .testTag("storage_limit_settings_card"),
        colors = CardDefaults.cardColors(containerColor = DarkSurfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.settings_local_studio_storage_limit_title),
                color = StudioCyanAccent,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
            )
            Text(
                text = stringResource(R.string.settings_local_studio_storage_limit_subtitle),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )

            StudioStorageProportionalBarChart(
                usedBytes = effectiveUsedBytes,
                totalBytes = effectiveTotalBytes
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(
                        R.string.settings_studio_storage_used_total_readout,
                        usedMbText,
                        totalMbValue,
                        usagePercentInt
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.testTag("studio_storage_used_total_text")
                )
                Text(
                    text = stringResource(R.string.settings_studio_storage_free_partition, freeGbText),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.testTag("studio_storage_free_partition_text")
                )
            }

            if (usageBreakdown != null) {
                val badgeTextRes = when {
                    usageBreakdown.isQuotaExceeded -> R.string.settings_local_studio_storage_quota_exceeded
                    usageBreakdown.isHighWaterMarkReached -> R.string.settings_local_studio_storage_quota_high_water
                    else -> R.string.settings_local_studio_storage_quota_ok
                }
                Text(
                    text = stringResource(badgeTextRes),
                    color = statusAccentColor,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.testTag("storage_limit_usage_summary_text")
                )

                StudioDirectorySpaceBreakdown(breakdown = usageBreakdown)
            }

            if (isEditing) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { raw ->
                            inputText = raw.filter { char -> char.isDigit() }.take(7)
                        },
                        label = { Text(stringResource(R.string.settings_local_studio_storage_limit_input_label)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("storage_limit_input"),
                        singleLine = true
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            inputText.toLongOrNull()
                                ?.takeIf { it > 0L }
                                ?.coerceIn(1L, 1_048_576L)
                                ?.let { onLimitChanged(it) }
                            isEditing = false
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("storage_limit_save_button"),
                        colors = ButtonDefaults.buttonColors(containerColor = ListeningPulseColor)
                    ) {
                        Text(stringResource(R.string.settings_local_studio_storage_limit_save))
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.settings_local_studio_storage_limit_mb_value, currentLimitMb),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        modifier = Modifier.testTag("storage_limit_value_text")
                    )
                    TextButton(
                        onClick = { isEditing = true },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("storage_limit_edit_button")
                    ) {
                        Text(
                            text = stringResource(R.string.settings_local_studio_storage_limit_edit),
                            color = GeminiCyanPrimary
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("studio_wifi_only_offload_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(R.string.settings_studio_wifi_only_offload_title),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                    )
                    Text(
                        text = stringResource(R.string.settings_studio_wifi_only_offload_subtitle),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                Switch(
                    checked = wifiOnlyOffload,
                    onCheckedChange = onWifiOnlyOffloadChanged,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("studio_wifi_only_offload_switch")
                )
            }

            Button(
                onClick = onSyncAndPruneNow,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("studio_sync_and_prune_now_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = GeminiCyanContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Text(
                    text = stringResource(R.string.settings_studio_sync_and_prune_now),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                )
            }

            HorizontalDivider(color = DarkSurfaceBorder)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        storageLogSnapshot = StudioStorageLifecycleLogger.readLogText(context)
                        showStorageLogDialog = true
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("studio_view_storage_log_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Description,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.settings_studio_view_log_button),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (onOpenDiagnosticsTab != null) {
                    OutlinedButton(
                        onClick = onOpenDiagnosticsTab,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("studio_open_diagnostics_tab_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.BugReport,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.settings_studio_open_diagnostics_button),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
